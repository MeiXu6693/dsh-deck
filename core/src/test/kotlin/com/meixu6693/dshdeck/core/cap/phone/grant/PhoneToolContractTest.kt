package com.meixu6693.dshdeck.core.cap.phone.grant

import com.meixu6693.dshdeck.core.agent.harnessPhoneToolSpecs
import org.junit.Assert.assertEquals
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
}