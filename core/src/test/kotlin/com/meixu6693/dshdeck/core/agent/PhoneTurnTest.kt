package com.meixu6693.dshdeck.core.agent

import com.meixu6693.dshdeck.core.screen.uistate.ActionResult
import com.meixu6693.dshdeck.core.testing.PhoneCall
import com.meixu6693.dshdeck.core.testing.PhoneScenario
import com.meixu6693.dshdeck.core.testing.Screen
import com.meixu6693.dshdeck.core.testing.ScriptedScreen
import com.meixu6693.dshdeck.core.testing.button
import com.meixu6693.dshdeck.core.testing.label
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneTurnTest {
    private val app = "com.android.settings"
    private val observe = PhoneCall("phone_observe")
    private fun tap(ref: String, snapshot: String) =
        PhoneCall("phone_tap", """{"ref":"$ref","snapshotId":"$snapshot"}""")

    @Test fun readingAfterATapShowsTheNewScreen() = runTest {
        val screen = ScriptedScreen(listOf(
            Screen(app, listOf(label("@e1", "设置", 80), button("@e2", "蓝牙", 300), button("@e3", "WLAN", 400))),
            Screen(app, listOf(label("@e1", "蓝牙", 80), label("@e2", "已开启", 300))),
        ))
        val run = PhoneScenario(screen, observe, tap("@e2", "s1"), observe, goal = "看看蓝牙开没开")
        assertTrue(run.run() is TaskState.Succeeded)
        assertTrue("已开启" in run.result(3).toString())
        assertEquals(listOf("tap @e2 s1"), screen.calls)
    }

    @Test fun staleReferenceNeedsANewObservation() = runTest {
        val screen = ScriptedScreen(
            listOf(Screen(app, listOf(button("@e1", "搜索", 100))), Screen(app, listOf(label("@e1", "搜索结果", 100)))),
            results = listOf(ActionResult.Failed("ref_expired")),
        )
        val run = PhoneScenario(screen, observe, tap("@e1", "s1"), observe, tap("@e1", "s2"))
        assertTrue(run.run() is TaskState.Succeeded)
        assertEquals("ref_expired", run.result(2)["error"]!!.jsonPrimitive.content)
        assertEquals("element_lost", run.result(2)["cause"]!!.jsonPrimitive.content)
        assertEquals("true", run.result(4)["ok"]!!.jsonPrimitive.content)
        assertEquals(listOf("tap @e1 s1", "tap @e1 s2"), screen.calls)
    }

    @Test fun stepLimitStopsBeforeAnotherPhoneAction() = runTest {
        val screen = ScriptedScreen(listOf(Screen(app, listOf(button("@e1", "搜索", 100)))))
        val run = PhoneScenario(screen, observe, tap("@e1", "s1"), maxSteps = 1)
        assertEquals(TaskState.Failed("Step limit reached", FailKind.StepLimit), run.run())
        assertEquals("step_limit", run.result(2)["error"]!!.jsonPrimitive.content)
        assertTrue(screen.calls.isEmpty())
    }
}
