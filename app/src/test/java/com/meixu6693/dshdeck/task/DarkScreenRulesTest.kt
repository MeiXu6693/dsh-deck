package com.meixu6693.dshdeck.task

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DarkScreenRulesTest {
    @Test
    fun takesOverOnlyWhileTaskRunsAndScreenIsUsable() {
        assertTrue(DarkScreenRules.takeOver(true, true, true, true, false))
        // 已经暗着时即使探测暂时说不可用,也要允许按键亮屏
        assertTrue(DarkScreenRules.takeOver(true, true, true, false, true))
        assertFalse(DarkScreenRules.takeOver(false, true, true, true, false))
        assertFalse(DarkScreenRules.takeOver(true, false, true, true, false))
        assertFalse(DarkScreenRules.takeOver(true, true, false, true, false))
        assertFalse(DarkScreenRules.takeOver(true, true, true, false, false))
    }

    @Test
    fun restoresOnlyOurMaxTimeout() {
        assertEquals(60_000L, (DarkScreenRules.timeoutToRestore(2_147_483_647, 60_000, 2_147_483_647) ?: -1).toLong())
        assertNull(DarkScreenRules.timeoutToRestore(30_000, 60_000, 2_147_483_647))
        assertNull(DarkScreenRules.timeoutToRestore(null, 60_000, 2_147_483_647))
        assertNull(DarkScreenRules.timeoutToRestore(2_147_483_647, -1, 2_147_483_647))
    }
}
