package com.meixu6693.dshdeck.task

import com.meixu6693.dshdeck.DeviceTaskState
import com.meixu6693.dshdeck.core.agent.ExternalAgent
import com.meixu6693.dshdeck.core.agent.ExternalTurn
import com.meixu6693.dshdeck.core.agent.FailKind
import com.meixu6693.dshdeck.core.agent.TaskState
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** Drives the same authorized phone turn as DSH. Only the client lives in the test process. */
internal class ScriptedAgent : ExternalAgent {
    data class Call(val number: Int, val result: String)

    private val calls = Channel<Call>(Channel.UNLIMITED)
    private val steps = Channel<suspend (ExternalTurn) -> Step>(Channel.UNLIMITED)
    private val count = AtomicInteger()
    private data class Step(val result: String = "", val end: TaskState? = null)

    val callCount get() = count.get()

    override suspend fun run(turn: ExternalTurn): TaskState {
        var result = ""
        while (true) {
            calls.send(Call(count.incrementAndGet(), result))
            val step = steps.receive()(turn)
            step.end?.let { return it }
            result = step.result
        }
    }

    fun feed(name: String, args: String = "{}") = step { turn ->
        check(turn.tools.any { it.name == name }) { "Not offered by this turn: $name" }
        val content = turn.call(name, Json.parseToJsonElement(args).jsonObject).content
        turn.activity(name, "", content["ok"].toString() == "false")
        content.toString()
    }

    fun step(action: suspend (ExternalTurn) -> String) {
        steps.trySend { turn -> Step(result = action(turn)) }.getOrThrow()
    }

    fun answer(text: String) {
        steps.trySend { Step(end = TaskState.Succeeded(text, verified = false, reviewed = false)) }.getOrThrow()
    }

    fun fail(reason: String) {
        steps.trySend { Step(end = TaskState.Failed(reason, FailKind.GaveUp)) }.getOrThrow()
    }

    fun awaitCall(): Call = runBlocking {
        withTimeoutOrNull(30_000) { calls.receive() }
            ?: error("No DSH turn received, state=" + DeviceTaskState.state.value.javaClass.simpleName)
    }
}
