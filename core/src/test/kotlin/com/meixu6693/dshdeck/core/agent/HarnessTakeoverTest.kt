package com.meixu6693.dshdeck.core.agent

import com.meixu6693.dshdeck.core.run.InputReceipt
import com.meixu6693.dshdeck.core.run.RunInput
import com.meixu6693.dshdeck.core.run.record.RunEvent
import com.meixu6693.dshdeck.core.run.record.RunSink
import com.meixu6693.dshdeck.core.testing.PhoneCall
import com.meixu6693.dshdeck.core.testing.PhoneScenario
import com.meixu6693.dshdeck.core.tool.FakeScreen
import com.meixu6693.dshdeck.core.tool.HandBack
import com.meixu6693.dshdeck.core.tool.HandBackOutcome
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HarnessTakeoverTest {
    private class ListSink : RunSink {
        val events = mutableListOf<RunEvent>()
        override fun event(e: RunEvent) { events += e }
    }

    private fun takeover(args: String = """{"reason":"login","message":"请登录"}""") = PhoneCall("hand_to_user", args)

    private suspend fun TestScope.handBack(
        back: HandBack,
        call: PhoneCall = takeover(),
        sink: RunSink = RunSink.NONE,
    ): PhoneScenario {
        val scenario = PhoneScenario(FakeScreen(), call, sink = sink)
        val run = async { scenario.run() }
        runCurrent()
        val task = scenario.task
        assertTrue(task.state.value.toString(), task.state.value is TaskState.WaitingTakeover)
        val id = requireNotNull(task.activeAsk).askId
        assertEquals(InputReceipt.NoPendingInteraction, scenario.inbox.send(RunInput.HandBack(back, "stale-id")))
        assertEquals(InputReceipt.Accepted, scenario.inbox.send(RunInput.HandBack(back, id)))
        val expected = if (back.outcome == HandBackOutcome.aborted) TaskState.Cancelled else TaskState.Succeeded("done")
        assertEquals(expected, run.await())
        assertEquals(expected, task.state.value)
        assertNull(task.activeAsk)
        assertEquals(InputReceipt.Closed, scenario.inbox.send(RunInput.HandBack(back, id)))
        return scenario
    }

    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content

    @Test fun paymentFieldsCarriedToState() = runTest {
        val call = takeover("""{"reason":"payment","message":"请付款","item":"咖啡豆 500g ×1","amount":"¥89.00","address":"上海市某路 1 号"}""")
        val scenario = PhoneScenario(FakeScreen(), call)
        val run = async { scenario.run() }
        runCurrent()
        assertEquals(
            TaskState.WaitingTakeover("payment", "请付款", item = "咖啡豆 500g ×1", amount = "¥89.00", address = "上海市某路 1 号"),
            scenario.task.state.value,
        )
        assertEquals(InputReceipt.Accepted, scenario.inbox.send(RunInput.HandBack(HandBack(HandBackOutcome.complete))))
        assertEquals(TaskState.Succeeded("done"), run.await())
    }

    @Test fun oneToolResultOnNormalHandBack() = runTest {
        val sink = ListSink()
        val scenario = handBack(HandBack(HandBackOutcome.complete), sink = sink)
        val result = sink.events.filterIsInstance<RunEvent.ToolResult>().single()
        assertEquals("hand_to_user", result.tool)
        assertEquals("external_1", result.callId)
        assertEquals("complete", scenario.result(1).s("outcome"))
        assertEquals("complete", Json.parseToJsonElement(result.resultJson).jsonObject.s("outcome"))
    }

    @Test fun completeResultHasNoteAndCounts() = runTest {
        val sink = ListSink()
        val back = HandBack(HandBackOutcome.complete, durationMs = 4200, inputCount = 3, stoppedAt = "订单详情")
        val r = handBack(back, sink = sink).result(1)
        assertTrue(r["ok"]!!.jsonPrimitive.boolean)
        assertEquals("complete", r.s("outcome"))
        assertEquals("4200", r.s("durationMs")); assertEquals("3", r.s("inputCount")); assertEquals("订单详情", r.s("stoppedAt"))
        assertEquals(UserExchange.HANDBACK_NOTE, r.s("note"))
        assertNull(r["instruction"])
        val ev = sink.events.filterIsInstance<RunEvent.Takeover>().single()
        assertEquals(RunEvent.Takeover(ev.atMs, "login", "complete", 4200, 3), ev)
    }

    @Test fun skippedIsNotSuccess() = runTest {
        val pay = takeover("""{"reason":"payment","message":"请付款","amount":"¥89.00"}""")
        val sink = ListSink()
        val r = handBack(HandBack(HandBackOutcome.skipped), pay, sink).result(1)
        assertFalse(r["ok"]!!.jsonPrimitive.boolean)
        assertEquals("skipped", r.s("outcome")); assertEquals("takeover_skipped", r.s("reason"))
        assertEquals("false", r.s("counts_as_failure")); assertEquals(UserExchange.NO_HANDBACK_NOTE, r.s("note"))
        assertNull(r["instruction"])
        val event = sink.events.filterIsInstance<RunEvent.Takeover>().single()
        assertEquals("payment", event.reason)
        assertEquals("skipped", event.outcome)
    }

    @Test fun handBackWithRestoreFailureReturnsRecoverableToolError() = runTest {
        val message = "Could not reopen com.chat."
        val result = handBack(HandBack(HandBackOutcome.complete, appReturnFailure = message)).result(1)
        assertEquals("complete", result.s("outcome"))
        assertEquals("target_app_restore_failed", result.s("error"))
        assertEquals(message, result.s("message"))
        assertEquals("false", result.s("ok"))
        assertEquals("true", result.s("recoverable"))
        assertEquals("false", result.s("counts_as_failure"))
    }

    @Test fun takeoverWaitsForTheOwnerWithoutExpiring() = runTest {
        val scenario = PhoneScenario(FakeScreen(), takeover())
        val run = async { scenario.run() }
        runCurrent()
        val waiting = scenario.task.state.value
        assertTrue(waiting is TaskState.WaitingTakeover)
        advanceTimeBy(16 * 60_000L)
        assertTrue(run.isActive)
        assertEquals(waiting, scenario.task.state.value)
        assertEquals(InputReceipt.Accepted, scenario.inbox.send(RunInput.HandBack(HandBack(HandBackOutcome.complete))))
        assertEquals(TaskState.Succeeded("done"), run.await())
        assertEquals("complete", scenario.result(1).s("outcome"))
    }

    @Test fun timeoutResultShape() = runTest {
        val r = handBack(HandBack(HandBackOutcome.timeout)).result(1)
        assertFalse(r["ok"]!!.jsonPrimitive.boolean)
        assertEquals("timeout", r.s("outcome")); assertEquals("takeover_timeout", r.s("reason"))
        assertEquals("false", r.s("counts_as_failure")); assertEquals(UserExchange.NO_HANDBACK_NOTE, r.s("note"))
        assertNull(r["durationMs"])
    }

    @Test fun userFinishedAddsVerifyOnlyRule() = runTest {
        val r = handBack(HandBack(HandBackOutcome.complete, userFinished = true)).result(1)
        assertEquals("complete", r.s("outcome")); assertEquals("true", r.s("userFinished"))
        assertEquals(UserExchange.HANDBACK_NOTE, r.s("note"))
        assertEquals(UserExchange.USER_FINISHED_PROMPT, r.s("instruction"))
    }

    @Test fun abortedCancelsTask() = runTest {
        val sink = ListSink()
        val scenario = handBack(HandBack(HandBackOutcome.aborted), sink = sink)
        assertTrue(scenario.inbox.wasCancelled)
        val waiting = sink.events.indexOfFirst { it is RunEvent.State && it.name == "waiting_takeover" }
        val aborted = sink.events.indexOfFirst { it is RunEvent.Takeover && it.outcome == "aborted" }
        val ended = sink.events.indexOfFirst { it is RunEvent.TaskEnded && it.outcome == "cancelled" }
        assertTrue(sink.events.toString(), waiting >= 0 && waiting < aborted && aborted < ended)
        assertEquals(1, sink.events.count { it is RunEvent.TaskEnded })
    }
}
