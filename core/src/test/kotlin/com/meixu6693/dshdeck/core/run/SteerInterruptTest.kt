package com.meixu6693.dshdeck.core.run

import com.meixu6693.dshdeck.core.action.ActionExecutor
import com.meixu6693.dshdeck.core.action.ActionOutcome
import com.meixu6693.dshdeck.core.action.ActionRecorder
import com.meixu6693.dshdeck.core.action.Origin
import com.meixu6693.dshdeck.core.action.OutwardPacing
import com.meixu6693.dshdeck.core.testing.phoneDispatcher
import com.meixu6693.dshdeck.core.safety.guard.OperationGuards
import com.meixu6693.dshdeck.core.model.Part
import com.meixu6693.dshdeck.core.run.record.RunSink
import com.meixu6693.dshdeck.core.tool.FakeScreen
import com.meixu6693.dshdeck.core.tool.execute
import com.meixu6693.dshdeck.core.screen.uistate.ActionResult
import com.meixu6693.dshdeck.core.screen.uistate.ScreenPort
import com.meixu6693.dshdeck.core.screen.uistate.ScreenSnapshot
import com.meixu6693.dshdeck.core.screen.uistate.UiElement
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** 插话可结束纯等待，保留剩余的最小操作间隔。 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SteerInterruptTest {
    @Test fun claimingMessagesLeavesTheInboxOpenUntilTheLastBatchIsRead() = runTest {
        val inbox = RunInbox()
        inbox.send(RunInput.Steer("m1", "一"))
        assertTrue(inbox.hasSteers())
        assertEquals(InputReceipt.Accepted, inbox.send(RunInput.Steer("m2", "二")))
        assertEquals(listOf("一", "二"), inbox.takeSteersOrClose().map { it.text })
        assertTrue(inbox.takeSteersOrClose().isEmpty())
        assertEquals(InputReceipt.NextTask, inbox.send(RunInput.Steer("m3", "三")))
    }

    /** 一屏只有一个「立即沟通」;记下点了几次。 */
    private class GreetPage : ScreenPort by FakeScreen() {
        val taps = mutableListOf<String>()
        private val shown = listOf(UiElement("@e1", "button", "立即沟通", 900, 300, listOf(800, 100, 999, 160), null, true, false, false))
        override suspend fun snapshot() = ScreenSnapshot("s1", "com.jobs", shown, 1080, 2400)
        override suspend fun peek() = snapshot()
        override suspend fun tapRef(ref: String, snapshotId: String) = ActionResult.Ok(changed = true).also { taps += ref }
    }

    @Test fun steerDuringTheOutwardGapSkipsTheActionAndTheGapStillHoldsNextTime() = runTest {
        val inbox = RunInbox()
        val screen = GreetPage()
        val tools = phoneDispatcher(screen)
        tools.execute(Part.ToolCall("o", "phone_observe", "{}"))
        val pacing = OutwardPacing.human(Random(9))
        val executor = ActionExecutor(tools, OperationGuards(), null, gate = {}, recorder = ActionRecorder(RunSink.NONE, { currentTime }), autonomous = true, pacing = pacing)
        suspend fun tap(id: String) = withContext(inbox.signal) {
            executor.run(Part.ToolCall(id, "phone_tap", """{"ref":"@e1","snapshotId":"s1"}"""), Origin.Model(1))
        }
        tap("c1")
        val gap = pacing.waitBefore("com.jobs", currentTime)
        assertTrue("$gap", gap > 2_000)
        val t0 = currentTime
        val sent = launch { delay(1_000); inbox.send(RunInput.Steer("m1", "先别发")) }
        val cut = tap("c2") as ActionOutcome.Ran
        sent.join()
        assertEquals(JsonPrimitive(SKIPPED_FOR_NEW_MESSAGE), cut.exec.content["error"])
        assertEquals(1_000L, currentTime - t0)
        assertEquals(listOf("@e1"), screen.taps)
        // 模型读到插话之后还要发:余下的间隔照样补上再做
        inbox.takeSteers()
        assertEquals(gap - 1_000, pacing.waitBefore("com.jobs", currentTime))
        tap("c3")
        assertTrue(currentTime - t0 >= gap)
        assertEquals(listOf("@e1", "@e1"), screen.taps)
    }
}
