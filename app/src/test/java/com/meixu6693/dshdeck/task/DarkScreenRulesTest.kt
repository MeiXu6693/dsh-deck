package com.meixu6693.dshdeck.task

import com.meixu6693.dshdeck.cap.phone.setup.DarkScreenAccess
import com.meixu6693.dshdeck.settings.DarkScreenMode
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
    fun respectsSelectedModeWhenOnlyOverlayIsAvailable() {
        val access = DarkScreenAccess(keyFilter = true, overlayPossible = true)
        assertTrue(access.supports(DarkScreenMode.Overlay))
        assertFalse(access.supports(DarkScreenMode.ScreenOff))
        assertTrue(access.copy(canPowerOff = true).supports(DarkScreenMode.ScreenOff))
        assertFalse(access.copy(keyFilter = false).supports(DarkScreenMode.Overlay))
    }

    @Test
    fun restoresOnlyOurMaxTimeout() {
        assertEquals(60_000L, (DarkScreenRules.timeoutToRestore(2_147_483_647, 60_000, 2_147_483_647) ?: -1).toLong())
        assertNull(DarkScreenRules.timeoutToRestore(30_000, 60_000, 2_147_483_647))
        assertNull(DarkScreenRules.timeoutToRestore(null, 60_000, 2_147_483_647))
        assertNull(DarkScreenRules.timeoutToRestore(2_147_483_647, -1, 2_147_483_647))
    }

    @Test
    fun releaseRequiresSameEligiblePressAndTogglesOnlyOnce() {
        val keys = VolumePresses()
        var running = true
        var toggles = 0
        fun event(time: Long, down: Boolean, repeat: Boolean = false, canceled: Boolean = false) =
            keys.handle(1, 24, time, down, repeat, canceled, { running }, { toggles++ })
        assertTrue(event(1, true))
        running = false
        assertTrue(event(1, false))
        assertEquals(0, toggles)
        running = true
        assertTrue(event(2, true))
        assertTrue(event(2, true, repeat = true))
        assertTrue(event(2, false))
        assertTrue(event(2, false))
        assertTrue(event(3, true))
        assertTrue(event(3, false, canceled = true))
        assertEquals(1, toggles)
    }

    @Test
    fun failedTimeoutWriteIsRetriedAndExistingMaximumIsPreserved() = kotlinx.coroutines.runBlocking {
        var writes = 0
        suspend fun write(value: Int): Boolean {
            assertEquals(60000, value)
            return ++writes == 2
        }
        assertFalse(DarkScreenRules.restoreTimeout(Int.MAX_VALUE, 60000, ::write))
        assertTrue(DarkScreenRules.restoreTimeout(Int.MAX_VALUE, 60000, ::write))
        assertTrue(DarkScreenRules.restoreTimeout(Int.MAX_VALUE, Int.MAX_VALUE, ::write))
        assertEquals(2, writes)
    }
}
