package com.meixu6693.dshdeck.webshell

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WebStartupTest {
    @Test fun lateUrlAndSlowHttpKeepOriginalProcess() = runTest {
        val reminders = mutableListOf<Long>()
        val address = CompletableDeferred<String>()
        launch { delay(121_000); address.complete("original") }
        var attempts = 0
        val ready = awaitWebReady(address, { true }, { reminders += currentTime }) {
            delay(5_000)
            ++attempts == 4
        }
        assertEquals("original", ready)
        assertEquals(listOf(45_000L), reminders)
        assertTrue(currentTime >= 141_000L)
    }

    @Test fun quickStartupDoesNotLeaveATimer() = runTest {
        assertEquals("ready", awaitWebReady(CompletableDeferred("ready"), { true }, { error("late") }) { true })
        assertEquals(0L, currentTime)
    }

    @Test fun deadProcessFailsEvenIfAnotherProcessHoldsStdout() = runTest {
        val failed = runCatching {
            awaitWebReady(CompletableDeferred(), { currentTime < 2_500 }, { error("late") }) { false }
        }
        assertTrue(failed.exceptionOrNull() is IllegalStateException)
        assertEquals(3_000L, currentTime)
    }

    @Test fun switchDuringWaitDoesNotCancelOrReuseTheOldUrl() = runTest {
        val address = CompletableDeferred<String>()
        var notified = false
        var probed = false
        val pending = async {
            awaitWebReady(address, { true }, { notified = true }) { probed = true; true }
        }
        delay(46_000)
        assertTrue(notified)
        pending.cancelAndJoin()
        assertTrue(address.complete("old"))
        assertFalse(probed)
    }
}
