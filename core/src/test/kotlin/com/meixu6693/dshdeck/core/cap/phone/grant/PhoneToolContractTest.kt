package com.meixu6693.dshdeck.core.cap.phone.grant

import com.meixu6693.dshdeck.core.agent.harnessPhoneToolSpecs
import com.meixu6693.dshdeck.core.assembly.HarnessPhoneTools
import com.meixu6693.dshdeck.core.assembly.harnessPhoneDispatcher
import com.meixu6693.dshdeck.core.assembly.harnessPhoneToolIndex
import com.meixu6693.dshdeck.core.run.Attendance
import com.meixu6693.dshdeck.core.run.RunId
import com.meixu6693.dshdeck.core.run.RunProvenance
import com.meixu6693.dshdeck.core.run.RunSpec
import com.meixu6693.dshdeck.core.screen.uistate.ScreenPort
import com.meixu6693.dshdeck.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import com.meixu6693.dshdeck.core.tool.ToolInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * MCP 对 agent 暴露的手机工具是契约：增删一个都要同时考虑「授权组」和「会话卡片标签」。
 * 这个快照故意写死，改了就要来改它——不是形式主义，是让人别顺手漏配。
 */
class PhoneToolContractTest {
    private val exposed = setOf(
        "hand_to_user",
        "phone_back",
        "phone_clear_text",
        "phone_launch_app",
        "phone_list_apps",
        "phone_list_elements",
        "phone_observe",
        "phone_press_key",
        "phone_scroll",
        "phone_swipe",
        "phone_system_command",
        "phone_tap",
        "phone_type_text",
        "request_confirmation",
    )

    @Test
    fun exposesExactlyTheContract() {
        val actual = harnessPhoneToolSpecs().map { it.name }.toSet()
        assertEquals(exposed, actual)
    }

    private val turn = RunSpec(RunId("handset"), "check", "thread")

    @Test fun runningTurnRegistersOnlyTheAdvertisedHandlers() {
        val dispatcher = harnessPhoneDispatcher(turn, FakeScreen())
        assertEquals(exposed, dispatcher.index.names)
        assertEquals(exposed, harnessPhoneToolIndex().names)
        for (name in exposed) assertSame(harnessPhoneToolIndex()[name], dispatcher.index[name])
        assertEquals(exposed, dispatcher.definitions().map { it.name }.toSet())
        val tool = checkNotNull(dispatcher.index["phone_launch_app"])
        assertFalse(HarnessPhoneTools.allows(object : ToolInfo by tool {}))
        assertFalse(HarnessPhoneTools.allows(null))
    }

    @Test fun confirmationOnlyRunDoesNotReadThePhone() = runTest {
        val delegate = FakeScreen()
        var reads = 0
        val screen = object : ScreenPort by delegate {
            override suspend fun peek() = delegate.peek().also { reads++ }
            override suspend fun snapshot() = delegate.snapshot().also { reads++ }
        }
        val restricted = harnessPhoneDispatcher(turn.copy(capabilities = emptySet()), screen)
        assertEquals(setOf("request_confirmation", "hand_to_user"), restricted.definitions().map { it.name }.toSet())
        assertEquals(emptyList<String>(), restricted.visibleText())
        assertEquals(0, reads)
    }

    @Test fun runPolicyCanOnlyReduceThePhoneCatalog() {
        val dialog = setOf("request_confirmation", "hand_to_user")
        val unattended = turn.copy(provenance = RunProvenance(attendance = Attendance.Unattended))
        assertEquals(exposed - dialog, harnessPhoneDispatcher(unattended, FakeScreen()).index.names)
        assertEquals(dialog, harnessPhoneDispatcher(turn.copy(capabilities = emptySet()), FakeScreen()).index.names)
        val readOnly = harnessPhoneDispatcher(turn.copy(readOnly = true), FakeScreen())
        assertFalse(readOnly.index.names.any { it in setOf("phone_tap", "phone_launch_app", "phone_system_command") })
    }
}
