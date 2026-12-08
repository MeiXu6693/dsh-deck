package com.meixu6693.dshdeck.core.cap.phone.grant

import com.meixu6693.dshdeck.core.agent.harnessPhoneToolSpecs
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 授权边界审计：MCP 暴露的每个手机动作都必须落到一个能力组。
 * 漏一个就等于那个工具不需要用户授权就能用——这是安全红线，用测试钉住。
 */
class PhoneToolCatalogCoverageTest {
    private val userOnly = setOf("ask_user", "hand_to_user", "request_confirmation")

    @Test
    fun everyPhoneToolHasACapabilityGroup() {
        val names = harnessPhoneToolSpecs().map { it.name }
        val ungrouped = names.filter { it !in userOnly && PhoneToolCatalog.groupOf(it) == null }
        assertTrue("这些手机工具没有能力组，会绕过授权: $ungrouped", ungrouped.isEmpty())
    }
}