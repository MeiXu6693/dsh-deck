package com.meixu6693.dshdeck.core.safety.gate

import com.meixu6693.dshdeck.core.agent.FailKind
import com.meixu6693.dshdeck.core.agent.TaskState
import com.meixu6693.dshdeck.core.run.record.RunEvent
import com.meixu6693.dshdeck.core.run.record.RunSink
import com.meixu6693.dshdeck.core.safety.gate.IrrevAction
import com.meixu6693.dshdeck.core.screen.uistate.ActionResult
import com.meixu6693.dshdeck.core.screen.uistate.ScreenPort
import com.meixu6693.dshdeck.core.screen.uistate.ScreenSnapshot
import com.meixu6693.dshdeck.core.screen.uistate.UiElement
import com.meixu6693.dshdeck.core.testing.PhoneCall
import com.meixu6693.dshdeck.core.testing.PhoneScenario
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 和张三的聊天页:标题、输入框、右下角按钮,聊天里有一笔要付的「转账 ¥25」:屏上有应付金额,这里的「提交订单」就要花钱,询问时要先同意。
 * 没打字时按钮是「+」,打了字变成「提交订单」(很多聊天 App 这样)。
 * [snapshot] 登记读屏(编号 s1、s2…),[peek] 不登记(编号 p1、p2…)。
 */
private class ChatScreen(var app: String = "com.chat") : ScreenPort {
    val taps = mutableListOf<String>()
    var reads = 0
    var peeks = 0
    var typed = ""
    /** 第几次之后的 peek 读不到屏。 */
    var peekFailsAfter = Int.MAX_VALUE
    /** 自绘界面:读屏一个元素也没有。 */
    var blank = false
    /** 替换第三个按钮上的字(例如付款按钮)。 */
    var button: String? = null
    private fun read(id: String) = ScreenSnapshot(id, app, if (blank) emptyList() else listOf(
        UiElement("@e1", "text", "张三", 500, 100, listOf(0, 0, 999, 80), null, false, false, false),
        UiElement("@e2", "edit", typed.ifEmpty { "发消息" }, 400, 2300, listOf(0, 900, 790, 999), null, true, true, false, hint = typed.isEmpty()),
        UiElement("@e3", "button", button ?: if (typed.isEmpty()) "+" else "提交订单", 950, 2300, listOf(800, 900, 990, 990), null, true, false, false),
        UiElement("@e4", "text", "转账 ¥25", 500, 1000, listOf(0, 400, 600, 460), null, false, false, false),
   ), 1080, 2400)
    override suspend fun snapshot(): ScreenSnapshot = read("s${++reads}")
    override suspend fun peek(): ScreenSnapshot {
        if (peeks >= peekFailsAfter) throw IllegalStateException("screen unreadable")
        return read("p${++peeks}")
    }
    override suspend fun screenshotPng(): ByteArray? = null
    override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps += ref; return ActionResult.Ok(changed = true) }
    override suspend fun tapXY(x: Int, y: Int): ActionResult { taps += "$x,$y"; return ActionResult.Ok(changed = true) }
    override suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult { typed = text; return ActionResult.Ok(changed = true) }
    override suspend fun clearText(ref: String?, snapshotId: String?) = ActionResult.Ok()
    override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean) = ActionResult.Ok()
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = ActionResult.Ok()
    override suspend fun back() = ActionResult.Ok()
    override suspend fun pressKey(keyCode: Int) = ActionResult.Ok()
    override suspend fun openApp(packageName: String, cold: Boolean) = ActionResult.Ok()
    override suspend fun waitStable(timeoutMs: Long) = true
    override suspend fun listApps() = listOf("com.chat" to "Chat")
}

private class ListSink : RunSink {
    val events = mutableListOf<RunEvent>()
    override fun event(e: RunEvent) { events += e }
}

private val OBSERVE get() = PhoneCall("phone_observe")
private val TYPE get() = PhoneCall("phone_type_text", """{"text":"明天见","ref":"@e2","snapshotId":"s1"}""")
private fun tapSend(snapshot: String = "s1") = PhoneCall("phone_tap", """{"ref":"@e3","snapshotId":"$snapshot"}""")
private fun ask(action: String = "order", target: String = " 张三 ", content: String = "明天见") =
    PhoneCall("request_confirmation", """{"action":"$action","target":"$target","content":"$content","amount":"¥25","app":"com.chat"}""")
private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content

@OptIn(ExperimentalCoroutinesApi::class)
class HarnessGateTest {
    @Test fun blockedWithoutConfirmation() = runTest {
        val s = ChatScreen(); val sink = ListSink()
        val m = PhoneScenario(
            s, OBSERVE, TYPE, tapSend(),
            PhoneCall("phone_type_text", """{"text":"明天见","pressEnter":true}"""),
            end = TaskState.Failed("没发", FailKind.GaveUp),
            sink = sink,
            goal = "给张三发明天见",
        )
        assertEquals(TaskState.Failed("没发", FailKind.GaveUp), m.run())
        assertTrue(s.taps.isEmpty())
        // 模型手里的读屏(s1)上按钮还是「+」,此刻已变成「提交订单」:按此刻的判
        val r = m.result(3)
        assertEquals("false", r.s("ok")); assertEquals("confirmation_required", r.s("error"))
        assertEquals("order", r.s("action")); assertEquals("提交订单", r.s("matched"))
        assertTrue(r.s("message").startsWith("This step spends money (order), so it was not run. First call request_confirmation"))
        assertTrue(r.s("message"), "uses it up whether it succeeds or not" in r.s("message"))
        // 打字后回车是发送:发消息不花钱,屏上有金额也照常做
        assertEquals(null, m.result(4)["error"])
        assertTrue("request_confirmation" in m.offered)
        assertEquals(listOf("required"), sink.events.filterIsInstance<RunEvent.Confirmation>().map { it.decision })
    }

    // C1:读屏后界面变了(「+」变「提交订单」),不带 target 的坐标点击也要拦
    @Test fun coordinateTapJudgedOnFreshScreen() = runTest {
        val s = ChatScreen()
        val m = PhoneScenario(
            s, OBSERVE,
            PhoneCall("phone_tap", """{"x":900,"y":950}"""), TYPE,
            PhoneCall("phone_tap", """{"x":900,"y":950}"""),
            end = TaskState.Failed("没发", FailKind.GaveUp),
        )
        m.run()
        assertEquals("「+」照常点", 1, s.taps.size)
        assertEquals("confirmation_required", m.result(4).s("error"))
        assertEquals(1, s.taps.size)
    }

    @Test fun allowedOnceAfterApproval() = runTest {
        val s = ChatScreen(); val sink = ListSink()
        val m = PhoneScenario(s, OBSERVE, TYPE, ask(), tapSend(), tapSend(), sink = sink, goal = "给张三发明天见")
        val run = async { m.run() }
        runCurrent()
        assertEquals(TaskState.WaitingConfirmation(ConfirmationRequest(IrrevAction.order, "张三", "明天见", "¥25", "com.chat")), m.task.state.value)
        m.task.answerConfirmation(true)
        assertEquals(TaskState.Succeeded("done"), run.await())
        assertEquals("true", m.result(3).s("approved"))
        assertTrue("uses it up whether it succeeds or not" in m.result(3).s("message"))
        assertEquals(listOf("@e3"), s.taps)
        assertEquals("confirmation_required", m.result(5).s("error"))
        assertEquals(listOf(null, "approved", "required"), sink.events.filterIsInstance<RunEvent.Confirmation>().map { it.decision })
    }

    // C3:同意绑定申报内容,中间点了别处就作废
    @Test fun approvalBoundToRequestAndNextAction() = runTest {
        val s = ChatScreen()
        val m = PhoneScenario(
            s, OBSERVE, TYPE, ask(target = "李四"), tapSend(), ask(),
            PhoneCall("phone_tap", """{"x":500,"y":40}"""), tapSend(),
            end = TaskState.Failed("没发", FailKind.GaveUp),
        )
        val run = async { m.run() }
        runCurrent(); m.task.answerConfirmation(true)
        runCurrent(); m.task.answerConfirmation(true)
        run.await()
        val r = m.result(4)
        assertEquals("confirmation_mismatch", r.s("error"))
        assertTrue(r.s("message"), "call request_confirmation again" in r.s("message"))
        // 第二次同意后先点了标题(放行执行),同意作废,再点发送又要确认
        assertEquals("confirmation_required", m.result(7).s("error"))
        assertEquals(1, s.taps.size)
    }

    @Test fun declinedReturnsErrorAndModelStops() = runTest {
        val s = ChatScreen()
        val m = PhoneScenario(
            s, OBSERVE, TYPE, ask(), tapSend(), ask(target = "张三"),
            end = TaskState.Failed("用户没同意,没有发送", FailKind.GaveUp),
            goal = "给张三发明天见",
        )
        val run = async { m.run() }
        runCurrent()
        m.task.answerConfirmation(false)
        assertEquals(TaskState.Failed("用户没同意,没有发送", FailKind.GaveUp), run.await())
        assertEquals("confirmation_declined", m.result(3).s("error"))
        assertEquals("The user did not approve. Do not try this action again; report where things stand, then end.", m.result(3).s("message"))
        assertEquals("confirmation_required", m.result(4).s("error"))
        // M2:同一 App 同类操作不再问,直接拒
        assertEquals("confirmation_declined", m.result(5).s("error"))
        assertTrue(s.taps.isEmpty())
    }

    @Test fun blockDoesNotTripFailureCircuit() = runTest {
        val s = ChatScreen()
        val taps = listOf(800 to 900, 850 to 900, 900 to 900, 950 to 900, 800 to 950, 850 to 950)
            .map { (x, y) -> PhoneCall("phone_tap", """{"x":$x,"y":$y}""") }
        val m = PhoneScenario(s, OBSERVE, TYPE, *taps.toTypedArray())
        assertEquals(TaskState.Succeeded("done"), m.run())
        assertTrue(s.taps.isEmpty())
        for (i in 3..8) {
            val res = m.result(i)
            assertEquals("confirmation_required", res.s("error"))
            assertFalse(res.toString(), "too_many_failures" in res.toString())
        }
    }

    @Test fun mismatchWhenDeclaredAppIsNotOnScreen() = runTest {
        val s = ChatScreen(app = "com.other")
        val m = PhoneScenario(s, OBSERVE, ask())
        assertEquals(TaskState.Succeeded("done"), m.run())
        assertEquals("confirmation_mismatch", m.result(2).s("error"))
        // M4:核对前台用 peek,不登记编号
        assertEquals(1, s.reads)
    }

    @Test fun paymentRequestIsRefused() = runTest {
        val s = ChatScreen()
        val m = PhoneScenario(s, OBSERVE, ask(action = "pay"))
        assertEquals(TaskState.Succeeded("done"), m.run())
        val r = m.result(2)
        assertEquals("payment_requires_takeover", r.s("error"))
        assertTrue(r.s("message"), "hand_to_user" in r.s("message"))
    }

    @Test fun payTapBlockedPointsToTakeoverOnly() = runTest {
        val s = ChatScreen().apply { button = "立即支付" }
        val m = PhoneScenario(s, OBSERVE, tapSend())
        m.run()
        assertTrue(s.taps.isEmpty())
        val r = m.result(2)
        assertEquals("confirmation_required", r.s("error")); assertEquals("pay", r.s("action"))
        val msg = r.s("message")
        // 付款单说一条路:不叫先申请确认再说付款不用它
        assertTrue(msg, "First call request_confirmation" !in msg)
        assertTrue(msg, "hand_to_user" in msg && "reason=payment" in msg)
        assertTrue(msg, "item" in msg && "amount" in msg && "address" in msg)
    }

    @Test fun cancelWhileWaitingConfirmation() = runTest {
        val m = PhoneScenario(ChatScreen(), OBSERVE, ask())
        val run = async { m.run() }
        runCurrent()
        assertTrue(m.task.state.value is TaskState.WaitingConfirmation)
        m.inbox.cancel()
        assertEquals(TaskState.Cancelled, run.await())
        assertEquals(TaskState.Cancelled, m.task.state.value)
    }

    @Test fun waitingDoesNotUseSteps() = runTest {
        val s = ChatScreen()
        val m = PhoneScenario(s, OBSERVE, TYPE, ask(), tapSend(), maxSteps = 4)
        val run = async { m.run() }
        runCurrent()
        m.task.answerConfirmation(true)
        assertEquals(TaskState.Succeeded("done"), run.await())
        assertEquals(listOf("@e3"), s.taps)
    }

    @Test fun approvalDoesNotCarryToNextTask() = runTest {
        val s = ChatScreen()
        val first = PhoneScenario(s, OBSERVE, TYPE, ask())
        val pending = async { first.run() }
        runCurrent()
        first.task.answerConfirmation(true)
        assertEquals(TaskState.Succeeded("done"), pending.await())
        val next = PhoneScenario(s, OBSERVE, tapSend("s2"))
        assertEquals(TaskState.Succeeded("done"), next.run())
        assertTrue(s.taps.isEmpty())
        assertEquals("confirmation_required", next.result(2).s("error"))
    }

    @Test fun unresolvedTapIsLoggedWithWhere() = runTest {
        val sink = ListSink()
        PhoneScenario(ChatScreen(), OBSERVE, PhoneCall("phone_tap", """{"x":500,"y":500}"""), PhoneCall("phone_tap", """{"ref":"@e3","snapshotId":"gone"}"""), sink = sink).run()
        val logs = sink.events.filterIsInstance<RunEvent.State>().filter { it.name == "gate_unresolved" }.map { it.detail }
        assertEquals(2, logs.size)
        assertEquals("phone_tap x=500,y=500 freshRead=true", logs[0])
        assertEquals("phone_tap ref=@e3 snapshotId=gone age=unknown", logs[1])
    }

    @Test fun coordinateTapOnHarmlessAndUnreadableScreensIsAudited() = runTest {
        for (screen in listOf(ChatScreen(), ChatScreen().apply { blank = true }, ChatScreen().apply { peekFailsAfter = 0 })) {
            val sink = ListSink()
            val m = PhoneScenario(screen, OBSERVE, PhoneCall("phone_tap", """{"x":500,"y":40}"""), sink = sink)
            assertEquals(TaskState.Succeeded("done"), m.run())
            assertEquals(1, screen.taps.size)
            assertEquals(1, sink.events.filterIsInstance<RunEvent.ToolResult>().count { it.tool == "phone_tap" })
            assertTrue(sink.events.none { it is RunEvent.Confirmation })
        }
    }

    // 申报必须带金额(只有花钱要同意)
    @Test fun requestNeedsAmount() = runTest {
        val noAmount = PhoneCall("request_confirmation", """{"action":"order","target":"耳机","content":"买一副耳机","app":"com.chat"}""")
        val m = PhoneScenario(ChatScreen(), OBSERVE, noAmount)
        m.run()
        val r = m.result(2)
        assertEquals("invalid_arguments", r.s("error"))
        assertTrue(r.s("message"), "amount" in r.s("message"))
    }

    // 未注册的工具不执行，也不消耗下一次单步确认。
    @Test fun approvalRejectsDoStepsUpFront() = runTest {
        val s = ChatScreen()
        val batch = PhoneCall("do_steps", """{"steps":[{"tool":"phone_tap","args":{"ref":"@e3","snapshotId":"s1"}},{"tool":"phone_back","args":{}}]}""")
        val m = PhoneScenario(s, OBSERVE, TYPE, ask(), batch, tapSend(), goal = "给张三发明天见")
        val run = async { m.run() }
        runCurrent()
        m.task.answerConfirmation(true)
        assertEquals(TaskState.Succeeded("done"), run.await())
        assertEquals("unknown_tool", m.result(4).s("error"))
        assertEquals(listOf("@e3"), s.taps)
    }
}
