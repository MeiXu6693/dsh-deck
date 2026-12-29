package com.meixu6693.dshdeck.core.agent

import com.meixu6693.dshdeck.core.action.ActionExecutor
import com.meixu6693.dshdeck.core.action.ActionOutcome
import com.meixu6693.dshdeck.core.action.ActionRecorder
import com.meixu6693.dshdeck.core.action.ApprovalSettings
import com.meixu6693.dshdeck.core.action.ConfirmChoice
import com.meixu6693.dshdeck.core.action.FollowUp
import com.meixu6693.dshdeck.core.action.Origin
import com.meixu6693.dshdeck.core.action.OutwardPacing
import com.meixu6693.dshdeck.core.assembly.HarnessPhoneTools
import com.meixu6693.dshdeck.core.model.Part
import com.meixu6693.dshdeck.core.run.Delivery
import com.meixu6693.dshdeck.core.run.Interaction
import com.meixu6693.dshdeck.core.run.RunEventBus
import com.meixu6693.dshdeck.core.run.RunInbox
import com.meixu6693.dshdeck.core.run.RunOrigin
import com.meixu6693.dshdeck.core.run.RunProvenance
import com.meixu6693.dshdeck.core.run.RunSpec
import com.meixu6693.dshdeck.core.run.record.Redactor
import com.meixu6693.dshdeck.core.run.record.RunEvent
import com.meixu6693.dshdeck.core.run.record.RunSink
import com.meixu6693.dshdeck.core.safety.gate.ConfirmationGate
import com.meixu6693.dshdeck.core.safety.gate.ConfirmationRequest
import com.meixu6693.dshdeck.core.safety.guard.OperationGuards
import com.meixu6693.dshdeck.core.screen.user.UserScreenMessage
import com.meixu6693.dshdeck.core.screen.user.UserScreenPrompt
import com.meixu6693.dshdeck.core.screen.user.UserScreenSource
import com.meixu6693.dshdeck.core.tool.HandBack
import com.meixu6693.dshdeck.core.tool.Outcome
import com.meixu6693.dshdeck.core.tool.ToolDispatcher
import com.meixu6693.dshdeck.core.tool.ToolExecution
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * One DSH task. The SDK or Web session owns the conversation and model requests.
 * This run only receives the current input and handles the phone and its approvals.
 */
class HarnessRun(
    private val agent: ExternalAgent,
    private val tools: ToolDispatcher,
    private val gate: suspend (setWaiting: (TaskState?) -> Unit) -> Unit,
    private val interaction: Interaction,
    private val selfPackage: String,
    private val outwardPacing: OutwardPacing,
    private val maxSteps: Int,
    inputTimeoutMs: Long,
    confirmTimeoutMs: Long,
    private val userScreens: UserScreenSource?,
    sink: RunSink,
    trace: RunSink?,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    init { require(maxSteps > 0) }

    val events = RunEventBus().also { bus ->
        bus.subscribe(sink)
        trace?.let { bus.subscribe(it) }
    }
    private val sink = RecordOrder(events).also { order ->
        tools.observer = { record { order.observed(RunEvent.Observed.of(it)) } }
    }

    private val _state = MutableStateFlow<TaskState>(TaskState.Idle)
    val state: StateFlow<TaskState> = _state.asStateFlow()
    val usedGroups: Set<String> get() = tools.used
    val activeAsk: Delivery.Ask? get() = user.activeAsk
    private val confirmations = ConfirmationGate()
    private val user = UserExchange(
        tools, confirmations, confirmTimeoutMs, inputTimeoutMs, { null },
        { _state.value = it }, ::emit, clock,
    )
    private var gateState: TaskState = TaskState.Idle
    @Volatile private var activeTurn: ExternalTurn? = null

    fun cancelInput(askId: String) = user.cancelInput(askId)
    fun answerInput(text: String) = user.answerInput(text)
    fun answerConfirmation(approved: Boolean) =
        user.answerConfirmation(if (approved) ConfirmChoice.Once else ConfirmChoice.Deny)

    suspend fun run(spec: RunSpec, inbox: RunInbox): TaskState {
        user.answerText = if (spec.provenance.origin == RunOrigin.Ui) ::inputText else { text -> text }
        user.begin(spec.threadId, spec.provenance, interaction)
        emit(RunEvent.TaskStarted(clock(), Redactor.text(spec.goal), "DeepSeek Harness",
            origin = spec.provenance.origin.takeIf { it != RunOrigin.Ui }?.name?.lowercase(),
            stepLimit = maxSteps.takeIf { it != UNLIMITED_STEPS }))
        var end: TaskState? = null
        try {
            val result = coroutineScope {
                // Bind before starting work so an already cancelled request cannot touch the phone.
                val task = async(inbox.signal, start = CoroutineStart.LAZY) {
                    runExternal(spec.goal, spec.provenance, inbox)
                }
                inbox.bind(object : RunInbox.Handler {
                    override suspend fun answer(text: String, askId: String?) = user.answerInput(text, askId)
                    override suspend fun confirm(choice: ConfirmChoice, askId: String?) = user.answerConfirmation(choice, askId)
                    override suspend fun handBack(result: HandBack, askId: String?) = user.resumeAfterTakeover(result, askId)
                    override fun cancel() = task.cancel()
                })
                task.await()
            }
            end = result
            return result
        } catch (e: CancellationException) {
            end = TaskState.Cancelled
            currentCoroutineContext().ensureActive()
            if (!inbox.wasCancelled) throw e
            return TaskState.Cancelled
        } finally {
            activeTurn = null
            inbox.close()
            user.clear()
            confirmations.reset()
            end?.let { _state.value = it }
            emit(ended(end))
        }
    }

    private suspend fun awaitGate() {
        try {
            gate { waiting ->
                _state.value = waiting ?: gateState
                if (waiting != null) emit(waitingEvent(waiting))
            }
        } finally {
            _state.value = gateState
        }
    }

    private suspend fun runExternal(raw: String, provenance: RunProvenance, inbox: RunInbox): TaskState {
        // A Web or SDK callback can run on a different job while the agent is still cleaning up.
        val owner = currentCoroutineContext().job
        fun accepts(turn: ExternalTurn) = activeTurn === turn && owner.isActive && !inbox.wasCancelled

        val offered = tools.offeredNow(all = true).filter { spec ->
            HarnessPhoneTools.allows(tools.index[spec.name])
        }
        val offeredNames = offered.mapTo(hashSetOf()) { it.name }
        val guards = OperationGuards(maxSteps)
        val recorder = ActionRecorder(sink, clock, saveScreen = { id, png -> sink.media(id, png) })
        val executor = ActionExecutor(tools, guards, confirmations, gate = {
            owner.ensureActive()
            awaitGate()
            owner.ensureActive()
        },
            recorder = recorder, offScreen = null, approvals = ApprovalSettings.ASK,
            provenance = provenance, selfPackage = selfPackage, autonomous = false, pacing = outwardPacing)
        val lock = Mutex()
        var step = 1
        fun running() = TaskState.Running(step, "")
        var terminal: TaskState? = null

        fun error(code: String) = ToolExecution(buildJsonObject { put("ok", false); put("error", code) })

        val externalStep = AtomicInteger()
        fun turn(text: String): ExternalTurn = object : ExternalTurn {
            override val prompt = text
            override val tools = offered
            override fun activity(name: String, summary: String, failed: Boolean) {
                if (!accepts(this)) return
                val stepNumber = externalStep.getAndIncrement()
                val kind = if (name in setOf("read", "grep", "glob", "ls")) "observe" else "act"
                emit(
                    RunEvent.Activity(
                        now(), stepNumber, kind, name,
                        target = summary.takeIf { it.isNotBlank() }?.let { RunEvent.clip(Redactor.text(it)) },
                        effect = if (failed) "failed" else null,
                        source = "harness", callId = "harness_$stepNumber", failed = failed,
                    )
                )
            }
            override fun preview(text: String) {
                if (!accepts(this)) return
                // Updates can arrive while an approval or action is in flight.
                val state = _state.value as? TaskState.Running ?: return
                if (state.tool == null) _state.compareAndSet(state, state.copy(preview = text))
            }
            override suspend fun approve(request: ConfirmationRequest): Boolean = choosePhonePermission(request).approved

            override suspend fun choosePhonePermission(request: ConfirmationRequest): ConfirmChoice = lock.withLock {
                if (!accepts(this) || terminal != null || inbox.hasSteers()) return@withLock ConfirmChoice.Deny
                user.awaitConfirmation(request, running()) ?: ConfirmChoice.Deny
            }
            override suspend fun call(name: String, arguments: JsonObject): ToolExecution = lock.withLock {
                if (!accepts(this) || terminal != null || inbox.hasSteers()) return@withLock error("task_paused")
                if (name !in offeredNames) return@withLock error("unknown_tool")
                if (step > maxSteps) {
                    terminal = TaskState.Failed("Step limit reached", FailKind.StepLimit)
                    return@withLock error("step_limit")
                }
                val currentStep = step++
                val state = TaskState.Running(currentStep, "", name, reason = this@HarnessRun.tools.callReason(name, arguments))
                gateState = state
                _state.value = state
                try {
                    val call = Part.ToolCall("external_$currentStep", name, arguments.toString())
                    val result = executor.run(call, Origin.Model(currentStep), object : FollowUp {
                        override suspend fun resolve(exec: ToolExecution): ToolExecution? = when (val outcome = exec.outcome) {
                            is Outcome.Confirm -> user.confirm(outcome, currentStep, state)
                            is Outcome.Input -> user.input(outcome, state)
                            is Outcome.Takeover -> {
                                confirmations.reset()
                                user.takeover(outcome, state)
                            }
                            else -> exec
                        }
                    })
                    val stop = guards.stop
                    if (stop != null) terminal = StopRules.guard(stop)
                    when (result) {
                        is ActionOutcome.Refused -> ToolExecution(result.content)
                        is ActionOutcome.Cancelled -> {
                        // A declined handback can arrive on a separate SDK callback coroutine.
                        inbox.cancel()
                        throw CancellationException("Phone action cancelled")
                    }
                        is ActionOutcome.Ran -> {
                            result.picture?.let { picture ->
                                result.shotId?.let { id ->
                                    record { sink.media(id, picture) }
                                    emit(RunEvent.Media(now(), id, currentStep, RunEvent.placeLabel(result.exec.place)))
                                }
                            }
                            result.exec.with(content = result.content)
                        }
                    }
                } finally {
                    if (accepts(this)) _state.value = running()
                }
            }
        }
        var prompt = user.answerText(raw)
        while (true) {
            _state.value = running()
            owner.ensureActive()
            val next = turn(prompt)
            activeTurn = next
            val end = try {
                agent.run(next)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return StopRules.modelFailed(e)
            } finally {
                activeTurn = null
            }
            terminal?.let { return it }
            if (end !is TaskState.Succeeded) return end
            val updates = inbox.takeSteersOrClose()
            if (updates.isEmpty()) return if (inbox.wasCancelled) TaskState.Cancelled else end
            val messages = updates.map { update ->
                emit(RunEvent.State(now(), "steer_received", detail(update.messageId)))
                user.answerText(update.text)
            }
            prompt = messages.joinToString("\n")
        }
    }

    /** Share only this message's files. The SDK resolves the workspace path and owns image handling. */
    private suspend fun inputText(raw: String): String {
        val source = userScreens ?: return raw
        val input = UserScreenMessage.parse(raw)
        if (!input.hasScreen) return raw
        val attachments = mutableListOf<Pair<String, Long>>()
        val zone = ZoneId.systemDefault()
        val lines = input.screens.mapIndexed { i, id ->
            val screen = try {
                source.screen(id)?.takeIf { it.id == id }?.let { item ->
                    if (item.blocked) return@let item
                    val size = source.imageSize(id)?.takeIf { it > 0 } ?: return@let null
                    attachments += "/workspace/screens/$id.jpg" to size
                    item
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                null
            }
            if (screen != null && !screen.blocked) tools.noteUserScreen(screen)
            UserScreenPrompt.said(id, screen, if (i == input.screens.lastIndex) input.words else "", zone)
        }
        return AttachmentLines.composeBytes(lines.joinToString("\n"), attachments)
    }

    private fun now() = clock()

    private fun detail(s: String) = RunEvent.clip(Redactor.text(s))

    private inline fun record(block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // 记录失败不影响任务
        }
    }

    private fun emit(e: RunEvent) = record { sink.event(e) }

    private fun ended(end: TaskState?): RunEvent.TaskEnded = when (end) {
        // 核对过却没能核实(含标成未确认的):记成 unverified,和评测、对话记录同一个说法
        is TaskState.Succeeded -> RunEvent.TaskEnded(now(), if (end.doubtful) "unverified" else "succeeded", Redactor.text(end.answer))
        is TaskState.Failed -> RunEvent.TaskEnded(now(), "failed", Redactor.text(end.reason), end.kind.name.lowercase())
        TaskState.Cancelled -> RunEvent.TaskEnded(now(), "cancelled", "已取消")
        else -> RunEvent.TaskEnded(now(), "error", "任务异常中断")
    }

    private fun waitingEvent(s: TaskState): RunEvent.State = when (s) {
        is TaskState.Held -> RunEvent.State(now(), s.reason.code, detail(s.reason.why))
        else -> RunEvent.State(now(), s::class.simpleName.orEmpty(), "")
    }

    companion object {
        const val UNLIMITED_STEPS = Int.MAX_VALUE
        const val DEFAULT_INPUT_TIMEOUT_MS = 15 * 60_000L
    }
}
