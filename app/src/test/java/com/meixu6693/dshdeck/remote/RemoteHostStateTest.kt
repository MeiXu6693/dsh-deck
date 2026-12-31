package com.meixu6693.dshdeck.remote

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RemoteHostStateTest {
    private var visible = false
    private var active = true
    private var losses = 0

    private fun TestScope.host(query: (suspend () -> Boolean?)? = null) =
        RemoteHostState(backgroundScope, { visible = it }, query, { active }, { losses++ }) {
            testScheduler.currentTime
        }

    @Test fun reconnectingDocumentCanRecoverWithoutLosingItsSession() = runTest {
        val host = host()
        host.report(true)
        assertTrue(visible)
        host.report(null)
        assertFalse(visible)
        advanceTimeBy(15_000)
        host.report(null)
        advanceTimeBy(9_000)
        host.report(false)
        repeat(4) {
            advanceTimeBy(10_000)
            host.report(false)
        }
        assertEquals(0, losses)
        host.report(true)
        assertTrue(visible)
    }

    @Test fun repeatedOfflineReportsDoNotExtendTheDeadline() = runTest {
        val host = host()
        repeat(3) {
            host.report(null)
            advanceTimeBy(10_000)
        }
        assertEquals(0, losses)
        runCurrent()
        assertEquals(1, losses)
        advanceTimeBy(60_000)
        assertEquals(1, losses)
    }

    @Test fun missingHeartbeatAndNavigationHaveSeparateLifetimes() = runTest {
        val host = host()
        host.report(true)
        advanceTimeBy(30_000)
        host.report(true)
        advanceTimeBy(34_999)
        assertEquals(0, losses)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, losses)
        assertFalse(visible)
        host.report(null)
        advanceTimeBy(15_000)
        host.reset()
        advanceTimeBy(60_000)
        assertEquals(1, losses)
    }

    @Test fun aPickerDoesNotUseUpTheDocumentsRecoveryTime() = runTest {
        val host = host()
        host.report(null)
        active = false
        advanceTimeBy(60_001)
        active = true
        advanceTimeBy(10_000)
        host.report(true)
        assertTrue(visible)
        assertEquals(0, losses)
    }

    @Test fun legacyStatusStillUsesTheReadOnlyCheckAndNeedsNoPulse() = runTest {
        var checks = 0
        val host = host { ++checks == 1 }
        host.report(true, legacy = true)
        advanceTimeBy(25_001)
        assertTrue(visible)
        advanceTimeBy(60_000)
        assertFalse(visible)
        assertEquals(2, checks)
        assertEquals(0, losses)
    }
}
