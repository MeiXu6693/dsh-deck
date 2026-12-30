package com.meixu6693.dshdeck.core.cap.phone.grant

import com.meixu6693.dshdeck.core.agent.harnessPhoneToolSpecs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 授权边界审计：MCP 暴露的每个手机动作都必须落到一个能力组。
 * 漏一个就等于那个工具不需要用户授权就能用——这是安全红线，用测试钉住。
 */
class PhoneToolCatalogCoverageTest {
    private val userOnly = setOf("hand_to_user", "request_confirmation")

    @Test
    fun groupsMatchTheIntendedCapability() {
        // 只断言「非空」还不够：把输入类错挂到观察组，等于不需要用户授权。
        val expected = mapOf(
            "phone_observe" to PhoneCapabilityGroup.OBSERVE,
            "phone_list_elements" to PhoneCapabilityGroup.OBSERVE,
            "phone_list_apps" to PhoneCapabilityGroup.OBSERVE,
            "phone_tap" to PhoneCapabilityGroup.INPUT,
            "phone_type_text" to PhoneCapabilityGroup.INPUT,
            "phone_clear_text" to PhoneCapabilityGroup.INPUT,
            "phone_scroll" to PhoneCapabilityGroup.INPUT,
            "phone_swipe" to PhoneCapabilityGroup.INPUT,
            "phone_back" to PhoneCapabilityGroup.INPUT,
            "phone_press_key" to PhoneCapabilityGroup.INPUT,
            "phone_launch_app" to PhoneCapabilityGroup.LAUNCH_APP,
            "phone_system_command" to PhoneCapabilityGroup.SYSTEM_COMMAND,
        )
        assertEquals(expected.keys, PhoneToolCatalog.publicTools)
        assertEquals(PhoneCapabilityGroup.OBSERVE, PhoneToolCatalog.groupOf("phone_screenshot"))
        for (name in userOnly + setOf("phone_type", "phone_clear", "unknown_tool")) {
            assertNull(name, PhoneToolCatalog.groupOf(name))
        }
        for ((tool, group) in expected) {
            assertEquals(tool, group, PhoneToolCatalog.groupOf(tool))
        }
    }

    @Test
    fun everyPhoneToolHasACapabilityGroup() {
        val names = harnessPhoneToolSpecs().map { it.name }
        assertEquals(PhoneToolCatalog.publicTools + userOnly, names.toSet())
        assertEquals(names.size, names.distinct().size)
        val ungrouped = names.filter { it !in userOnly && PhoneToolCatalog.groupOf(it) == null }
        assertTrue("这些手机工具没有能力组，会绕过授权: $ungrouped", ungrouped.isEmpty())
    }
}
