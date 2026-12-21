package com.meixu6693.dshdeck.cap.phone.a11y

import com.meixu6693.dshdeck.cap.phone.setup.DarkScreenAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VolumeKeyDarkScreenRulesTest {
    @Test
    fun takesOverOnlyWithSwitchOnAndUsableScreenUnlessAlreadyDark() {
        assertTrue(VolumeKeyDarkScreenRules.takeOver(true, true, true, false))
        // 已经暗着时即使探测暂时说不可用,也要允许按键亮屏
        assertTrue(VolumeKeyDarkScreenRules.takeOver(true, false, false, true))
        // 总开关关掉后绝不接管,连已经暗着也必须放行音量键
        assertFalse(VolumeKeyDarkScreenRules.takeOver(false, true, true, false))
        assertFalse(VolumeKeyDarkScreenRules.takeOver(false, false, false, true))
        assertFalse(VolumeKeyDarkScreenRules.takeOver(true, false, true, false))
        assertFalse(VolumeKeyDarkScreenRules.takeOver(true, true, false, false))
    }

    @Test
    fun availableRequiresAccessibilityOrPhysicalScreenOff() {
        val access = DarkScreenAccess(keyFilter = true, overlayPossible = true)
        assertTrue(access.available)
        assertTrue(access.copy(canPowerOff = true).available)
        assertFalse(access.copy(keyFilter = false).available)
        assertFalse(DarkScreenAccess().available)
    }

    @Test
    fun restoresOnlyOurMaxTimeout() {
        assertEquals(60_000L, (VolumeKeyDarkScreenRules.timeoutToRestore(2_147_483_647, 60_000, 2_147_483_647) ?: -1).toLong())
        assertNull(VolumeKeyDarkScreenRules.timeoutToRestore(30_000, 60_000, 2_147_483_647))
        assertNull(VolumeKeyDarkScreenRules.timeoutToRestore(null, 60_000, 2_147_483_647))
        assertNull(VolumeKeyDarkScreenRules.timeoutToRestore(2_147_483_647, -1, 2_147_483_647))
    }

    @Test
    fun releaseRequiresSameEligiblePressAndTogglesOnlyOnce() {
        val keys = VolumePresses()
        var usable = true
        var toggles = 0
        fun event(time: Long, down: Boolean, repeat: Boolean = false, canceled: Boolean = false) =
            keys.handle(1, 24, time, time, down, repeat, canceled, { usable }, { toggles++ })
        assertTrue(event(1, true))
        usable = false
        assertTrue(event(1, false))
        assertEquals(0, toggles)
        usable = true
        assertTrue(event(2, true))
        assertTrue(event(2, true, repeat = true))
        assertTrue(event(2, false))
        assertTrue(event(2, false))
        assertTrue(event(3, true))
        assertTrue(event(3, false, canceled = true))
        assertEquals(1, toggles)
    }

    @Test
    fun holdingVolumeKeyAdjustsVolumeRepeatedlyWithoutTogglingScreen() {
        val scheduled = mutableListOf<Pair<Long, () -> Unit>>()
        val adjusted = mutableListOf<Int>()
        var toggles = 0
        val keys = VolumePresses(
            longPressTimeout = 500,
            repeatDelay = 50,
            schedule = { delay, action -> scheduled += delay to action },
        )
        fun event(down: Boolean, eventTime: Long, key: Int = 24) =
            keys.handle(1, key, 1000, eventTime, down, false, false, { true }, { toggles++ }) { adjusted += it }
        fun tick(): Long {
            val (delay, action) = scheduled.removeAt(0)
            action()
            return delay
        }

        assertTrue(event(true, 1000))
        assertEquals(listOf(500L), scheduled.map { it.first })

        assertEquals(500L, tick())
        assertEquals(listOf(24), adjusted)
        assertEquals(listOf(50L), scheduled.map { it.first })
        assertEquals(50L, tick())
        assertEquals(listOf(24, 24), adjusted)
        assertTrue(event(false, 1700))
        assertEquals(0, toggles)
        scheduled.removeAt(0).second()
        assertEquals(listOf(24, 24), adjusted)
        assertTrue(event(false, 1700))
    }

    @Test
    fun releaseAtLongPressThresholdDoesNotToggleEvenIfTimerIsLate() {
        val scheduled = mutableListOf<Pair<Long, () -> Unit>>()
        val adjusted = mutableListOf<Int>()
        var toggles = 0
        val keys = VolumePresses(500, 50) { delay, action -> scheduled += delay to action }
        fun event(down: Boolean, eventTime: Long) =
            keys.handle(2, 25, 2000, eventTime, down, false, false, { true }, { toggles++ }) { adjusted += it }

        assertTrue(event(true, 2000))
        assertTrue(event(false, 2500))
        assertEquals(listOf(25), adjusted)
        assertEquals(0, toggles)
        scheduled.single().second()
        assertEquals(listOf(25), adjusted)
        assertEquals(0, toggles)
    }

    @Test
    fun ineligiblePressStaysWithSystemAndCancelStopsHeldRepeat() {
        val scheduled = mutableListOf<Pair<Long, () -> Unit>>()
        var toggles = 0
        var adjusted = 0
        var usable = false
        val keys = VolumePresses(500, 50) { delay, action -> scheduled += delay to action }
        fun event(time: Long, down: Boolean) =
            keys.handle(3, 24, time, time, down, false, false, { usable }, { toggles++ }) { adjusted++ }

        assertFalse(event(3000, true))
        assertFalse(event(3500, false))
        assertTrue(scheduled.isEmpty())
        assertEquals(0, toggles)
        assertEquals(0, adjusted)

        usable = true
        assertTrue(event(4000, true))
        assertEquals(1, scheduled.size)
        keys.cancel()
        scheduled.single().second()
        assertEquals(0, adjusted)
        assertEquals(0, toggles)
    }

    @Test
    fun failedTimeoutWriteIsRetriedAndExistingMaximumIsPreserved() = kotlinx.coroutines.runBlocking {
        var writes = 0
        suspend fun write(value: Int): Boolean {
            assertEquals(60000, value)
            return ++writes == 2
        }
        assertFalse(VolumeKeyDarkScreenRules.restoreTimeout(Int.MAX_VALUE, 60000, ::write))
        assertTrue(VolumeKeyDarkScreenRules.restoreTimeout(Int.MAX_VALUE, 60000, ::write))
        assertTrue(VolumeKeyDarkScreenRules.restoreTimeout(Int.MAX_VALUE, Int.MAX_VALUE, ::write))
        assertEquals(2, writes)
    }
}
