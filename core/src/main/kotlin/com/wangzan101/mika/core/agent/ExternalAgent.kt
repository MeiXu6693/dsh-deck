package com.wangzan101.mika.core.agent

import com.wangzan101.mika.core.action.ActionExecutor
import com.wangzan101.mika.core.action.ActionOutcome
import com.wangzan101.mika.core.action.ActionRecorder
import com.wangzan101.mika.core.action.ApprovalSettings
import com.wangzan101.mika.core.action.Origin
import com.wangzan101.mika.core.model.Part
import com.wangzan101.mika.core.model.ToolSpec
import com.wangzan101.mika.core.run.RunInbox
import com.wangzan101.mika.core.run.record.RunEvent
import com.wangzan101.mika.core.safety.gate.ConfirmationRequest
import com.wangzan101.mika.core.safety.guard.OperationGuards
import com.wangzan101.mika.core.tool.Outcome
import com.wangzan101.mika.core.tool.ToolExecution
import com.wangzan101.mika.core.tool.Verb
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A decision engine that owns its prompt loop. Mika owns the task, approvals and execution. */
fun interface ExternalAgent {
    suspend fun run(turn: ExternalTurn): TaskState
}

interface ExternalTurn {
    val prompt: String
    val tools: List<ToolSpec>
    fun preview(text: String)
    suspend fun call(name: String, arguments: JsonObject): ToolExecution
    suspend fun approve(request: ConfirmationRequest): Boolean
}

private val phoneVerbs = setOf(
    Verb.Observe, Verb.ListElements, Verb.Screenshot, Verb.ListApps, Verb.LaunchApp,
    Verb.Tap, Verb.TypeText, Verb.ClearText, Verb.Scroll, Verb.Swipe, Verb.Back,
    Verb.RequestConfirmation, Verb.HandToUser, Verb.AskUser,
)

internal suspend fun AgentLoop.runExternal(
    external: ExternalAgent, raw: String, prior: List<Turn>, inbox: RunInbox?,
): TaskState {
    val opening = prepareOpening(raw, prior)
    val offered = tools.offeredNow(all = true).filter { spec ->
        tools.verb(spec.name) in phoneVerbs &&
            (tools.index[spec.name]?.sandboxCallable == true ||
                tools.verb(spec.name) in setOf(Verb.RequestConfirmation, Verb.HandToUser, Verb.AskUser))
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

    fun turn(text: String): ExternalTurn = object : ExternalTurn {
        override val prompt = text
        override val tools = offered
        override fun preview(text: String) {
            // Updates can arrive while an approval or action is in flight.
            val state = _state.value as? TaskState.Running ?: return
            if (state.tool == null) _state.compareAndSet(state, state.copy(preview = text))
        }
        override suspend fun approve(request: ConfirmationRequest): Boolean = lock.withLock {
            if (terminal != null || inbox?.hasSteers() == true) return@withLock false
            user.awaitConfirmation(request, running())?.approved == true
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
                val result = executor.run(call, Origin.Model(currentStep), object : com.wangzan101.mika.core.action.FollowUp {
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
