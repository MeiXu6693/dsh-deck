package com.meixu6693.dshdeck.core.cap.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ClickPolicyTest {
    @Test
    fun noAppIsAnException() {
        // 只按权限控制决定能不能操作：任何包名都不再按「受保护应用」拦截。
        assertEquals(ClickPolicy.Strategy.PacedTouch, ClickPolicy.strategyFor("com.tencent.mm"))
        assertEquals(ClickPolicy.Strategy.PacedTouch, ClickPolicy.strategyFor("com.eg.android.AlipayGphone"))
        assertEquals(ClickPolicy.Strategy.PacedTouch, ClickPolicy.strategyFor("com.icbc.mobile"))
    }

    @Test
    fun ordinaryAppsUsePacedTouch() {
        assertEquals(ClickPolicy.Strategy.PacedTouch, ClickPolicy.strategyFor("com.android.calculator2"))
        assertEquals(ClickPolicy.Strategy.PacedTouch, ClickPolicy.strategyFor(null))
    }

    @Test
    fun userOverrideWins() {
        val s = ClickPolicy.strategyFor("com.tencent.mm") { ClickPolicy.Strategy.Semantic }
        assertEquals(ClickPolicy.Strategy.Semantic, s)
    }

    @Test
    fun riskKeywordsDetected() {
        assertEquals("安全验证", ClickPolicy.looksLikeRisk(listOf("请完成安全验证后继续")))
        assertNull(ClickPolicy.looksLikeRisk(listOf("设置", "取消")))
    }

    @Test
    fun injectionSwitch() {
        assertEquals(ClickPolicy.Injection.Auto, ClickPolicy.injection)
        ClickPolicy.setInjection(ClickPolicy.Injection.Gesture)
        assertEquals(ClickPolicy.Injection.Gesture, ClickPolicy.injection)
        ClickPolicy.setInjection(ClickPolicy.Injection.Auto)
    }
}