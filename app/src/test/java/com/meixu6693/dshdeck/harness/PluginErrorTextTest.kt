package com.meixu6693.dshdeck.harness

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 插件安装失败的错误归类：界面只显示一句能操作的话，原始 pnpm 输出留在操作日志里。 */
class PluginErrorTextTest {
    @Test
    fun reportsMissingRegistryVersionWithPackageName() {
        val raw = "[ERR_PNPM_NO_MATCHING_VERSION] No matching version found for dsh-deck-bridge@0.3.1"
        val text = pluginErrorText(raw)
        assertTrue(text, text.contains("dsh-deck-bridge@0.3.1"))
        assertTrue(text, text.contains("registry"))
    }

    @Test
    fun mapsNetworkFailures() {
        assertTrue(pluginErrorText("request to https://registry.npmjs.org failed, ETIMEDOUT").contains("网络"))
    }

    @Test
    fun keepsUnknownMessage() {
        assertEquals("boom", pluginErrorText("boom"))
    }

    @Test
    fun blankBecomesGeneric() {
        assertEquals("操作失败", pluginErrorText(null))
        assertEquals("操作失败", pluginErrorText("  "))
    }
}