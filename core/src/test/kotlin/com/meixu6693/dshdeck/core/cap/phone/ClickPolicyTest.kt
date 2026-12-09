package com.meixu6693.dshdeck.core.cap.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClickPolicyTest {
    @Test
    fun riskAppsGoToHandoff() {
        assertEquals(ClickPolicy.Strategy.Handoff, ClickPolicy.strategyFor("com.tencent.mm"))
        assertEquals(ClickPolicy.Strategy.Handoff, ClickPolicy.strategyFor("com.eg.android.AlipayGphone"))
        assertEquals(ClickPolicy.Strategy.Handoff, ClickPolicy.strategyFor("com.icbc.mobile"))
        assertEquals("微信", ClickPolicy.labelOf("com.tencent.mm"))
    }

    @Test
    fun otherAppsUseSemanticFirst() {
        assertEquals(ClickPolicy.Strategy.PacedTouch, ClickPolicy.strategyFor("com.android.calculator2"))
        assertEquals(ClickPolicy.Strategy.PacedTouch, ClickPolicy.strategyFor(null))
    }

    @Test
    fun overrideWins() {
        val override = ClickPolicy.Strategy.Semantic
        assertEquals(override, ClickPolicy.strategyFor("com.android.calculator2") { override })
        assertEquals(ClickPolicy.Strategy.Semantic, ClickPolicy.strategyFor("com.tencent.mm") { override })
    }

    @Test
    fun riskPageKeywordsAreDetected() {
        assertEquals("安全验证", ClickPolicy.looksLikeRisk(listOf("请完成", "安全验证后继续")))
        assertEquals("环境异常", ClickPolicy.looksLikeRisk(listOf("环境异常，请稍后再试")))
        assertNull(ClickPolicy.looksLikeRisk(listOf("设置", "返回")))
    }

    @Test
    fun auditRecordsViaAndRisk() {
        ClickPolicy.record("node")
        assertEquals("node", ClickPolicy.lastVia)
        ClickPolicy.markRisk("安全验证")
        assertEquals("安全验证", ClickPolicy.lastRisk)
        ClickPolicy.clearRisk()
        assertNull(ClickPolicy.lastRisk)
    }

    @Test
    fun categoryListCoversCoreGroups() {
        val labels = ClickPolicy.riskApps.map { it.label }.toSet()
        assertTrue(labels.containsAll(listOf("微信", "支付宝", "工商银行", "铁路12306")))
    }
}