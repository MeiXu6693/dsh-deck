package com.meixu6693.dshdeck.core.action

import com.meixu6693.dshdeck.core.agent.TaskState
import com.meixu6693.dshdeck.core.run.record.RunEvent
import com.meixu6693.dshdeck.core.run.record.RunSink
import com.meixu6693.dshdeck.core.screen.uistate.ActionResult
import com.meixu6693.dshdeck.core.screen.uistate.ScreenPort
import com.meixu6693.dshdeck.core.screen.uistate.ScreenSnapshot
import com.meixu6693.dshdeck.core.screen.uistate.UiElement
import com.meixu6693.dshdeck.core.screen.uistate.WebInfo
import com.meixu6693.dshdeck.core.testing.PhoneCall
import com.meixu6693.dshdeck.core.testing.PhoneScenario
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private fun el(ref: String, role: String, name: String, b: List<Int>, editable: Boolean = false, secret: Boolean = false) =
    UiElement(ref, role, name, 0, 0, b, null, !editable, editable, false, secret = secret)

/** 和 [title] 的聊天页:标题、输入框、「发送」,另有「卸载」按钮、密码框、一个普通按钮和一行「删除」。 */
private fun chatPage(title: String = "张三") = listOf(
    el("@e1", "text", title, listOf(0, 0, 999, 80)),
    el("@e2", "edit", "明天见", listOf(0, 900, 790, 999), editable = true),
    el("@e3", "button", "发送", listOf(800, 900, 990, 990)),
    el("@e4", "button", "卸载", listOf(0, 300, 300, 360)),
    el("@e5", "edit", "", listOf(0, 400, 999, 460), editable = true, secret = true),
    el("@e6", "button", "表情", listOf(400, 300, 600, 360)),
    el("@e7", "button", "删除", listOf(800, 500, 990, 560)),
)

/** 结算页:店名、合计金额和「提交订单」「立即支付」。 */
private val checkoutPage = listOf(
    el("@e1", "text", "耳机店", listOf(0, 0, 999, 80)),
    el("@e2", "text", "合计 ¥25", listOf(0, 800, 600, 860)),
    el("@e3", "button", "提交订单", listOf(600, 900, 990, 990)),
    el("@e4", "button", "立即支付", listOf(0, 900, 590, 990)),
)

/** 普通提交页:待遇是区间金额,不是这次操作要付的钱。 */
private val applicationPage = listOf(
    el("@e1", "text", "示例对象", listOf(0, 0, 999, 80)),
    el("@e2", "text", "150-200元/天", listOf(0, 200, 999, 260)),
    el("@e3", "button", "立即沟通", listOf(600, 900, 990, 990)),
)

/** 捐赠按钮是明确的金额动作,页面是否有合计都要拦。 */
private val donationPage = listOf(
    el("@e1", "text", "公益项目", listOf(0, 0, 999, 80)),
    el("@e2", "text", "150-200元", listOf(0, 200, 999, 260)),
    el("@e3", "button", "确认捐赠", listOf(600, 900, 990, 990)),
)

private class Chat(var app: String = "com.chat", var web: WebInfo? = null, var page: List<UiElement> = chatPage()) : ScreenPort {
    val taps = mutableListOf<String>()
    val typed = mutableListOf<String>()
    var opened = mutableListOf<String>()
    private var reads = 0
    private fun read(id: String) = ScreenSnapshot(id, app, page, 1080, 2400, web = web)
    override suspend fun snapshot(): ScreenSnapshot = read("s${++reads}")
    override suspend fun peek(): ScreenSnapshot = read("p$reads")
    override suspend fun screenshotPng(): ByteArray? = null
    override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps += ref; return ActionResult.Ok(changed = true) }
    override suspend fun tapXY(x: Int, y: Int): ActionResult { taps += "$x,$y"; return ActionResult.Ok(changed = true) }
    override suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult { typed += text; return ActionResult.Ok(changed = true) }
    override suspend fun clearText(ref: String?, snapshotId: String?) = ActionResult.Ok()
    override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean) = ActionResult.Ok()
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = ActionResult.Ok()
    override suspend fun back() = ActionResult.Ok()
    override suspend fun pressKey(keyCode: Int) = ActionResult.Ok()
    override suspend fun openApp(packageName: String, cold: Boolean): ActionResult { opened += packageName; return ActionResult.Ok() }
    override suspend fun waitStable(timeoutMs: Long) = true
    override suspend fun listApps() = listOf("com.chat" to "Chat")
}

private class Events : RunSink {
    val all = mutableListOf<RunEvent>()
    override fun event(e: RunEvent) { all += e }
}

private val OBSERVE get() = PhoneCall("phone_observe")
private fun tap(ref: String) = PhoneCall("phone_tap", """{"ref":"$ref","snapshotId":"s1"}""")
private fun type(ref: String, text: String) = PhoneCall("phone_type_text", """{"text":"$text","ref":"$ref","snapshotId":"s1"}""")
private val ASK_ORDER get() =
    PhoneCall("request_confirmation", """{"action":"order","target":"耳机店","content":"一副耳机","amount":"¥25","app":"com.chat"}""")
private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content

/** 询问时只有花钱的那一步先问用户;别的(发送、删除、卸载、密码框、一般改动)都直接做。 */
@OptIn(ExperimentalCoroutinesApi::class)
class PaymentOnlyAskTest {
    @Test fun sendsWithoutAskingAndAudits() = runTest {
        val s = Chat(); val sink = Events()
        val m = PhoneScenario(s, OBSERVE, tap("@e3"), sink = sink)
        m.run()
        assertEquals(listOf("@e3"), s.taps)
        val audit = sink.all.filterIsInstance<RunEvent.Approval>().single()
        assertEquals(listOf("model", "send", "External", "false", "allowed"),
            listOf(audit.source, audit.action, audit.risk, audit.payment.toString(), audit.decision))
        assertTrue(sink.all.none { it is RunEvent.Confirmation })
    }

    @Test fun deletingUninstallingTypingPasswordsAndPlainTapsAllRunWithoutAsking() = runTest {
        val s = Chat()
        val m = PhoneScenario(s, OBSERVE, tap("@e7"), tap("@e4"), type("@e5", "x"), tap("@e6"))
        m.run()
        assertEquals(listOf("@e7", "@e4", "@e6"), s.taps)
        assertEquals(listOf("x"), s.typed)
    }

    @Test fun placingAnOrderAsksFirst() = runTest {
        val s = Chat(page = checkoutPage); val sink = Events()
        val m = PhoneScenario(s, OBSERVE, tap("@e3"), sink = sink)
        m.run()
        assertTrue(s.taps.isEmpty())
        val r = m.result(2)
        assertEquals("confirmation_required", r.s("error"))
        assertTrue(r.s("message"), "request_confirmation" in r.s("message"))
        val audit = sink.all.filterIsInstance<RunEvent.Approval>().single()
        assertEquals(listOf("true", "required"), listOf(audit.payment.toString(), audit.decision))
    }

    @Test fun salaryRangeDoesNotCauseAConfirmationLoop() = runTest {
        val s = Chat(page = applicationPage); val sink = Events()
        val m = PhoneScenario(s, OBSERVE, tap("@e3"), sink = sink)
        m.run()
        assertEquals(listOf("@e3"), s.taps)
        assertEquals("true", m.result(2).s("ok"))
        assertTrue(sink.all.none { it is RunEvent.Confirmation })
    }

    @Test fun browsingFinancialJobTitlesDoesNotRequirePaymentConfirmation() = runTest {
        for (title in listOf("跨境支付产品经理", "付款专员", "转账会计", "结算会计")) {
            val s = Chat(app = "com.example.jobs", page = applicationPage.map {
                if (it.ref == "@e1") it.copy(name = title, role = "link") else it
            })
            val sink = Events()
            val m = PhoneScenario(s, OBSERVE, tap("@e1"), sink = sink, goal = "查看岗位详情")
            m.run()
            assertEquals(title, listOf("@e1"), s.taps)
            assertEquals("true", m.result(2).s("ok"))
            assertTrue(sink.all.none { it is RunEvent.Confirmation })
        }
    }

    @Test fun financialJobTitleAndSalaryDoNotTurnContactIntoPayment() = runTest {
        val s = Chat(page = applicationPage.map {
            if (it.ref == "@e1") it.copy(name = "跨境支付产品经理") else it
        })
        val m = PhoneScenario(s, OBSERVE, tap("@e3"))
        m.run()
        assertEquals(listOf("@e3"), s.taps)
        assertEquals("true", m.result(2).s("ok"))
    }

    @Test fun donationStillRequiresUserTakeover() = runTest {
        val s = Chat(page = donationPage)
        val m = PhoneScenario(s, OBSERVE, tap("@e3"))
        m.run()
        assertTrue(s.taps.isEmpty())
        assertEquals("confirmation_required", m.result(2).s("error"))
        assertTrue(m.result(2).s("message"), "hand_to_user" in m.result(2).s("message"))
    }

    @Test fun payingIsHandedToTheUser() = runTest {
        val s = Chat(page = checkoutPage)
        val m = PhoneScenario(s, OBSERVE, tap("@e4"))
        m.run()
        assertTrue(s.taps.isEmpty())
        val r = m.result(2)
        assertEquals("confirmation_required", r.s("error"))
        assertTrue(r.s("message"), "hand_to_user" in r.s("message"))
    }

    @Test fun anApprovedOrderRunsOnceOnlyAndTheCardHasOneChoice() = runTest {
        val s = Chat(page = checkoutPage)
        val m = PhoneScenario(s, OBSERVE, ASK_ORDER, tap("@e3"), tap("@e3"))
        val run = async { m.run() }
        runCurrent()
        assertTrue(m.task.state.value is TaskState.WaitingConfirmation)
        m.task.answerConfirmation(true)
        run.await()
        assertEquals(listOf("@e3"), s.taps)
        assertEquals("confirmation_required", m.result(4).s("error"))
    }

    @Test fun confirmationIsOnlyForSpendingMoney() = runTest {
        // 写不出金额的申请(发消息)不交给用户,直接告诉模型去做
        val s = Chat()
        val send = PhoneCall("request_confirmation", """{"action":"send","target":"张三","content":"明天见","app":"com.chat"}""")
        val m = PhoneScenario(s, OBSERVE, send, tap("@e3"))
        m.run()
        val r = m.result(2)
        assertEquals("false", r.s("ok"))
        assertTrue(r.toString(), "amount" in r.toString())
        assertEquals(listOf("@e3"), s.taps)
    }

    @Test fun retryingAnOrderNeverGrantsApproval() = runTest {
        val s = Chat(page = checkoutPage)
        val m = PhoneScenario(s, OBSERVE, tap("@e3"), tap("@e3"))
        m.run()
        assertEquals("confirmation_required", m.result(2).s("error"))
        assertEquals("confirmation_required", m.result(3).s("error"))
        assertTrue(s.taps.isEmpty())
    }

    @Test fun batchIsUnavailableEvenWithValidArguments() = runTest {
        val batch = PhoneCall("do_steps", """{"steps":[{"tool":"phone_tap","args":{"ref":"@e3","snapshotId":"s1"}}]}""")
        for (screen in listOf(Chat(), Chat(page = checkoutPage))) {
            val m = PhoneScenario(screen, OBSERVE, batch)
            m.run()
            assertEquals("unknown_tool", m.result(2).s("error"))
            assertTrue(screen.taps.isEmpty())
        }
    }

    @Test fun unansweredConfirmationIsDeclinedAfterTheTimeout() = runTest {
        val s = Chat(page = checkoutPage); val sink = Events()
        val m = PhoneScenario(s, OBSERVE, ASK_ORDER, sink = sink, timeout = 60_000)
        m.run()
        assertEquals("confirmation_declined", m.result(2).s("error"))
        assertEquals(listOf(null, "timed_out"), sink.all.filterIsInstance<RunEvent.Confirmation>().map { it.decision })
    }

    @Test fun deckNeverOperatesItself() = runTest {
        // 屏上是 Deck 自己:不点
        val s = Chat(app = "com.deck")
        val m = PhoneScenario(s, OBSERVE, tap("@e6"), selfPackage = "com.deck")
        m.run()
        assertTrue(s.taps.isEmpty())
        assertEquals("own_app", m.result(2).s("error"))
        // 从别的 App 打开 Deck、打开它的应用详情:不做
        s.app = "com.chat"
        val m2 = PhoneScenario(
            s, OBSERVE,
            PhoneCall("phone_launch_app", """{"package":"com.deck"}"""),
            PhoneCall("phone_open_link", """{"action":"android.settings.APPLICATION_DETAILS_SETTINGS","uri":"package:com.deck"}"""),
            selfPackage = "com.deck",
        )
        m2.run()
        assertTrue(s.opened.isEmpty())
        assertEquals("own_app", m2.result(2).s("error"))
        assertEquals("unknown_tool", m2.result(3).s("error"))
    }
}
