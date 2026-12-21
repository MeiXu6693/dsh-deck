package com.meixu6693.dshdeck.webshell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 探活去抖：一次回环超时不算断线，连续三次才算。 */
class HostHealthTest {
    @Test
    fun aSingleProbeTimeoutIsNotADisconnect() {
        val tracker = HostHealthTracker()
        assertFalse(tracker.onProbe(false))
        assertFalse(tracker.isDown)
        assertEquals(1, tracker.consecutiveFailures)
    }

    @Test
    fun threeConsecutiveTimeoutsMeanDisconnected() {
        val tracker = HostHealthTracker()
        assertFalse(tracker.onProbe(false))
        assertFalse(tracker.onProbe(false))
        assertTrue(tracker.onProbe(false))
        assertTrue(tracker.isDown)
        assertEquals(HostHealthTracker.FAILURES_TO_DOWN, tracker.consecutiveFailures)
    }

    @Test
    fun oneSuccessClearsTheFailureCount() {
        val tracker = HostHealthTracker()
        tracker.onProbe(false)
        tracker.onProbe(false)
        assertFalse(tracker.onProbe(true))
        assertEquals(0, tracker.consecutiveFailures)
        assertFalse(tracker.isDown)
    }

    @Test
    fun failuresCapAtTheThreshold() {
        val tracker = HostHealthTracker()
        repeat(10) { tracker.onProbe(false) }
        assertEquals(HostHealthTracker.FAILURES_TO_DOWN, tracker.consecutiveFailures)
    }

    @Test
    fun resetForgetsPreviousFailures() {
        val tracker = HostHealthTracker()
        repeat(3) { tracker.onProbe(false) }
        tracker.reset()
        assertFalse(tracker.isDown)
        assertEquals(0, tracker.consecutiveFailures)
    }
}

/** 退出分类：自己关的不提示；正常跑过一阵的意外退出只自动恢复一次。 */
class HostExitTest {
    @Test
    fun ourOwnCloseIsNeverReported() {
        assertEquals(HostExitAction.Expected, hostExitAction(expected = true, uptimeMs = 0))
        assertEquals(HostExitAction.Expected, hostExitAction(expected = true, uptimeMs = 10 * HEALTHY_UPTIME_MS))
    }

    @Test
    fun healthyUnexpectedExitRecoversOnce() {
        assertEquals(HostExitAction.RecoverOnce, hostExitAction(expected = false, uptimeMs = HEALTHY_UPTIME_MS))
    }

    @Test
    fun quickUnexpectedExitIsReported() {
        assertEquals(HostExitAction.Report, hostExitAction(expected = false, uptimeMs = HEALTHY_UPTIME_MS - 1))
    }

    @Test
    fun zeroCodeAfterLongRunStillRecovers() {
        assertEquals(HostExitAction.RecoverOnce, hostExitAction(expected = false, uptimeMs = 10 * HEALTHY_UPTIME_MS))
    }
}
