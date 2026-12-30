package com.meixu6693.dshdeck.webshell

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HostRestartTest {
    @Test fun repeatedRetryKeepsCleanupAndStartsOnlyTheLastHost() = runTest {
        val hosts = HostRestart(this)
        val events = mutableListOf<String>()
        val cancelled = CompletableDeferred<Unit>()
        val exited = CompletableDeferred<Unit>()
        hosts.start({ error("timeout") }) {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) { cancelled.await() }
                events.add("joined")
            }
        }
        runCurrent()
        hosts.stop {
            events.add("close")
            exited.await()
        }
        hosts.start({ error("timeout") }) { events.add("stale") }
        assertTrue(events.isEmpty())
        runCurrent()
        assertTrue(events.isEmpty())
        cancelled.complete(Unit)
        runCurrent()
        assertEquals(listOf("joined", "close"), events)
        hosts.stop {}
        hosts.start({ error("timeout") }) { events.add("new") }
        runCurrent()
        assertTrue(hosts.stopping)
        exited.complete(Unit)
        runCurrent()
        assertEquals(listOf("joined", "close", "new"), events)
        assertFalse(hosts.stopping)
    }

    @Test fun quitDuringRetryWaitsForExitWithoutStartingAnotherHost() = runTest {
        val hosts = HostRestart(this)
        val exited = CompletableDeferred<Unit>()
        hosts.stop { exited.await() }
        hosts.start({ error("timeout") }) { error("started after quit") }
        runCurrent()
        val stopped = hosts.stop {}
        runCurrent()
        assertNull(hosts.owner)
        assertFalse(stopped.isCompleted)
        exited.complete(Unit)
        stopped.await()
        assertFalse(hosts.stopping)
    }

    @Test fun timedOutRetryCannotBypassAnUnfinishedClose() = runTest {
        val hosts = HostRestart(this)
        val exited = CompletableDeferred<Unit>()
        var timedOut = false
        var launched = false
        hosts.stop { exited.await() }
        hosts.start({ timedOut = true }) { error("old host still alive") }
        advanceTimeBy(10_001)
        assertTrue(timedOut)
        assertTrue(hosts.stopping)
        hosts.start({ error("timeout") }) { launched = true }
        runCurrent()
        assertFalse(launched)
        exited.complete(Unit)
        runCurrent()
        assertTrue(launched)
    }
}
