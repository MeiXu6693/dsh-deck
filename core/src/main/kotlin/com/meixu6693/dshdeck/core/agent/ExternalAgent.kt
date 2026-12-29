package com.meixu6693.dshdeck.core.agent

import com.meixu6693.dshdeck.core.action.ActionExecutor
import com.meixu6693.dshdeck.core.action.ActionOutcome
import com.meixu6693.dshdeck.core.action.ActionRecorder
import com.meixu6693.dshdeck.core.action.ApprovalSettings
import com.meixu6693.dshdeck.core.action.ConfirmChoice
import com.meixu6693.dshdeck.core.action.Origin
import com.meixu6693.dshdeck.core.model.Part
import com.meixu6693.dshdeck.core.model.ToolSpec
import com.meixu6693.dshdeck.core.run.RunInbox
import com.meixu6693.dshdeck.core.run.record.Redactor
import com.meixu6693.dshdeck.core.run.record.RunEvent
import com.meixu6693.dshdeck.core.safety.gate.ConfirmationRequest
import com.meixu6693.dshdeck.core.safety.guard.OperationGuards
import com.meixu6693.dshdeck.core.tool.Outcome
import com.meixu6693.dshdeck.core.tool.ToolExecution
import com.meixu6693.dshdeck.core.tool.Verb
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A decision engine that owns its prompt loop. Deck owns the task, approvals and execution. */
fun interface ExternalAgent {
    suspend fun run(turn: ExternalTurn): TaskState
}

interface ExternalTurn {
    val prompt: String
    val tools: List<ToolSpec>
    fun preview(text: String)

    /** One external tool call worth showing as a work step; the default hides agents that do not stream steps. */
    fun activity(name: String, summary: String, failed: Boolean) {}

    suspend fun call(name: String, arguments: JsonObject): ToolExecution
    suspend fun approve(request: ConfirmationRequest): Boolean
    suspend fun choosePhonePermission(request: ConfirmationRequest): ConfirmChoice =
        if (approve(request)) ConfirmChoice.Once else ConfirmChoice.Deny
}

private val phoneVerbs = setOf(
    Verb.Observe, Verb.ListElements, Verb.Screenshot, Verb.ListApps, Verb.LaunchApp,
    Verb.Tap, Verb.TypeText, Verb.ClearText, Verb.Scroll, Verb.Swipe, Verb.Back, Verb.PressKey, Verb.PhoneCommand,
    Verb.RequestConfirmation, Verb.HandToUser, Verb.AskUser,
)

/** Candidate descriptions for a scheduled DSH turn before Android has allocated its run. */
fun harnessPhoneToolSpecs(): List<ToolSpec> =
    com.meixu6693.dshdeck.core.assembly.allTools().filter {
        it.verb in phoneVerbs && (it.sandboxCallable || it.verb in userPhoneVerbs)
    }.map { it.def.spec() }

private val userPhoneVerbs = setOf(Verb.RequestConfirmation, Verb.HandToUser)

internal suspend fun AgentLoop.runExternal(
    external: ExternalAgent, raw: String, prior: List<Turn>, inbox: RunInbox?,
): TaskState {
    val opening = prepareOpening(raw, prior)
    val offered = tools.offeredNow(all = true).filter { spec ->
        tools.verb(spec.name) in phoneVerbs &&
            (tools.index[spec.name]?.sandboxCallable == true ||
                tools.verb(spec.name) in userPhoneVerbs)
    }
    val offeredNames = offered.mapTo(hashSetOf()) { it.name }
    val guards = OperationGuards(maxSteps)
    val recorder = ActionRecorder(sink, clock, saveScreen = { id, png -> sink.media(id, png) })
    val executor = ActionExecutor(tools, guards, confirmations, gate = ::awaitGate,
        recorder = recorder, offScreen = null, approvals = ApprovalSettings.ASK,
        provenance = provenance, selfPackage = selfPackage, autonomous = false, pacing = outwardPacing)
    val lock = Mutex()
    var step = 1
    fun running() = TaskState.Running(step, "")
    var terminal: TaskState? = null

    fun error(code: String) = ToolExecution(buildJsonObject { put("ok", false); put("error", code) })

    var externalStep = 0
    fun turn(text: String): ExternalTurn = object : ExternalTurn {
        override val prompt = text
        override val tools = offered
        override fun activity(name: String, summary: String, failed: Boolean) {
            val stepNumber = externalStep++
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
            // Updates can arrive while an approval or action is in flight.
            val state = _state.value as? TaskState.Running ?: return
            if (state.tool == null) _state.compareAndSet(state, state.copy(preview = text))
        }
        override suspend fun approve(request: ConfirmationRequest): Boolean = choosePhonePermission(request).approved

        override suspend fun choosePhonePermission(request: ConfirmationRequest): ConfirmChoice = lock.withLock {
            if (terminal != null || inbox?.hasSteers() == true) return@withLock ConfirmChoice.Deny
            user.awaitConfirmation(request, running()) ?: ConfirmChoice.Deny
        }
        override suspend fun call(name: String, arguments: JsonObject): ToolExecution = lock.withLock {
            if (terminal != null || inbox?.hasSteers() == true) return@withLock error("task_paused")
            if (name !in offeredNames) return@withLock error("unknown_tool")
            if (step > maxSteps) {
                terminal = TaskState.Failed("Step limit reached", FailKind.StepLimit)
                return@withLock error("step_limit")
            }
            val currentStep = step++
            val state = TaskState.Running(currentStep, "", name, reason = this@runExternal.tools.callReason(name, arguments))
            gateState = state
            _state.value = state
            try {
                val call = Part.ToolCall("external_$currentStep", name, arguments.toString())
                val result = executor.run(call, Origin.Model(currentStep), object : com.meixu6693.dshdeck.core.action.FollowUp {
                    override suspend fun resolve(exec: ToolExecution): ToolExecution? = when (val outcome = exec.outcome) {
                        is Outcome.Confirm -> user.confirm(outcome, currentStep, state)
                        is Outcome.Input -> user.input(outcome, state)
                        is Outcome.Takeover -> {
                            confirmations?.reset()
                            user.takeover(outcome, state)
                        }
                        else -> exec
                    }
                })
                val stop = guards.stop
                if (stop != null) terminal = StopRules.guard(stop)
                when (result) {
                    is ActionOutcome.Refused -> ToolExecution(result.content)
                    is ActionOutcome.Cancelled -> throw CancellationException("Phone action cancelled")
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
                _state.value = running()
            }
        }
    }
    var prompt = opening.task
    while (true) {
        _state.value = running()
        val end = try {
            external.run(turn(prompt))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return StopRules.modelFailed(e)
        }
        terminal?.let { return it }
        if (end !is TaskState.Succeeded || inbox?.closeUnlessSteered() != false) return end
        val updates = inbox.takeSteers()
        appendSteers(mutableListOf(), updates)
        prompt = updates.joinToString("\n") { it.text }
    }
}
