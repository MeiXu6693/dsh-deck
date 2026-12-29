package com.meixu6693.dshdeck.core.tool

import com.meixu6693.dshdeck.core.assembly.toolDispatcher
import com.meixu6693.dshdeck.core.safety.gate.IrreversibleDetector
import com.meixu6693.dshdeck.core.safety.gate.classify
import com.meixu6693.dshdeck.core.model.Part
import com.meixu6693.dshdeck.core.safety.gate.IrrevAction
import com.meixu6693.dshdeck.core.screen.uistate.ScreenPort
import com.meixu6693.dshdeck.core.screen.uistate.ScreenSnapshot
import com.meixu6693.dshdeck.core.screen.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 真机任务里几类失败的通用修法:读不到窗口不等于没打开、网页打不开照实报、搜索框里回车不算发送。 */
class RealTaskFailuresTest {
    private var n = 0
    private fun call(name: String, args: String = "{}") = Part.ToolCall("c${++n}", name, args)
    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content

    /** 打开了 App、窗口却读不到(安全窗口、启动画面):读屏只有包名,没有元素。 */
    private class UnreadableScreen(private val inner: FakeScreen = FakeScreen(), var unreadable: String? = "com.bank") : ScreenPort by inner {
        override suspend fun snapshot() = ScreenSnapshot("p${++reads}", null, emptyList(), 1080, 2400, unreadableApp = unreadable)
        override suspend fun peek() = snapshot()
        var reads = 0
    }

    @Test fun openButUnreadableWindowIsNotNothingOpen() = runTest {
        val d = toolDispatcher(UnreadableScreen())
        val o = d.execute(call("phone_observe")).content
        assertEquals("com.bank", o.s("currentApp"))
        assertEquals("false", o.s("readable"))
        val hint = o.s("hint")
        assertTrue(hint, "do not launch it again" in hint && "hand_to_user" in hint)
        assertFalse("back once" in hint)
        // 启动后到了前台却读不到:照实说,不叫人再启动
        val l = d.execute(call("phone_launch_app", """{"package":"com.bank"}""")).content
        assertEquals("true", l.s("ok")); assertEquals("false", l.s("readable"))
        assertTrue(l.s("hint"), "do not launch it again" in l.s("hint"))
        val c = d.execute(call("phone_diagnose")).content
        assertEquals("com.bank", c.s("currentApp"))
        assertTrue(c.s("hint"), "do not launch it again" in c.s("hint"))
    }

    @Test fun nothingLaunchedStillSaysStartWithLaunch() = runTest {
        val empty = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = ScreenSnapshot("p1", null, emptyList(), 1080, 2400, hasWindow = false)
            override suspend fun peek() = snapshot()
        }
        val o = toolDispatcher(empty).execute(call("phone_observe")).content
        assertTrue(o.s("hint"), "phone_launch_app" in o.s("hint"))
        assertFalse("readable" in o)
    }

    @Test fun appThatNeverReachesTheForegroundIsAFailure() = runTest {
        val screen = FakeScreen().apply { result = com.meixu6693.dshdeck.core.screen.uistate.ActionResult.Failed("app_not_in_front", hint = "In the foreground now: com.launcher.") }
        val r = toolDispatcher(screen).execute(call("phone_launch_app", """{"package":"com.x"}""")).content
        assertEquals("false", r.s("ok")); assertEquals("app_not_in_front", r.s("error"))
        assertTrue(r.s("message"), "did not come to the foreground" in r.s("message") && "com.launcher" in r.s("message"))
    }

    private fun el(name: String, role: String = "EditText", hint: Boolean = false, placeholder: String? = null, search: Boolean = false) =
        UiElement("@e1", role, name, 540, 50, listOf(0, 0, 999, 100), null, true, true, false, hint = hint, focused = true, placeholder = placeholder, searchField = search)
    private fun snap(vararg e: UiElement) = ScreenSnapshot("p1", "com.app", e.toList(), 1080, 2400)
    private fun args(json: String) = Json.parseToJsonElement(json).jsonObject
    private val enter = args("""{"text":"耳机","pressEnter":true}""")

    @Test fun enterInASearchFieldIsReversibleByElementSemantics() {
        // 打了字之后名字就是打的字:靠控件自己的提示语、角色或语义认出搜索框
        assertNull(IrreversibleDetector.classify("phone_type_text", enter, snap(el("耳机", placeholder = "搜索商品"))))
        assertNull(IrreversibleDetector.classify("phone_type_text", enter, snap(el("耳机", role = "SearchView\$SearchAutoComplete"))))
        assertNull(IrreversibleDetector.classify("web_type_text", enter, snap(el("耳机", role = "searchbox"))))
        assertNull(IrreversibleDetector.classify("web_type_text", enter, snap(el("耳机", role = "textbox", search = true))))
        // 别的输入框里回车照旧按发送
        assertEquals(IrrevAction.send, IrreversibleDetector.classify("phone_type_text", enter, snap(el("耳机", placeholder = "说点什么")))?.action)
        assertEquals(IrrevAction.send, IrreversibleDetector.classify("phone_type_text", enter, snap(el("帮我搜索一下")))?.action)
    }
}
