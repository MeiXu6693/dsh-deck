package com.meixu6693.dshdeck.cap.sandbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class AptProgressTest {
    @Test
    fun parsesProgressEventsAndMapsUnknownTotalsToNull() {
        val event = AptProgress.parseLine("DECK_APT_PROGRESS FETCH 1048576 8388608 3 18 65536")
        assertEquals(
            AptProgress.Event.Progress(
                stage = AptProgress.Stage.FETCH,
                receivedBytes = 1_048_576,
                totalBytes = 8_388_608,
                packagesDone = 3,
                packagesTotal = 18,
                bytesPerSecond = 65_536,
            ),
            event,
        )
        val state = AptProgress.reduce(null, event)
        assertEquals(AptProgress.Stage.FETCH, state.stage)
        assertEquals(1_048_576L, state.receivedBytes)
        assertEquals(8_388_608L, state.totalBytes)
        assertEquals(3, state.packagesDone)
        assertEquals(18, state.packagesTotal)
        assertEquals(65_536L, state.bytesPerSecond)
        assertNull(state.retryReason)
        assertNull(state.failure)

        val unknown = AptProgress.parseLine("DECK_APT_PROGRESS FETCH 0 -1 0 -1 -1")
        assertNotNull(unknown)
        val unknownState = AptProgress.reduce(null, unknown)
        assertEquals(0L, unknownState.receivedBytes)
        assertNull(unknownState.totalBytes)
        assertEquals(0, unknownState.packagesDone)
        assertNull(unknownState.packagesTotal)
        assertNull(unknownState.bytesPerSecond)
    }

    @Test
    fun parsesRetryAndFailureLines() {
        assertEquals(AptProgress.Event.Retry("slow"), AptProgress.parseLine("DECK_APT_RETRY slow"))
        assertEquals(AptProgress.Event.Retry("stalled"), AptProgress.parseLine("DECK_APT_RETRY stalled"))
        assertEquals(AptProgress.Event.Retry("network"), AptProgress.parseLine("DECK_APT_RETRY network"))
        assertEquals(AptProgress.Event.Fail("integrity"), AptProgress.parseLine("DECK_APT_FAIL integrity"))
        assertNull(AptProgress.parseLine("DECK_APT_RETRY unknown"))
        assertNull(AptProgress.parseLine("DECK_APT_RETRY"))
        assertNull(AptProgress.parseLine("DECK_APT_FAIL"))
    }

    @Test
    fun acceptsTrailingCrLfAndRejectsEmbeddedControlCharacters() {
        assertNotNull(AptProgress.parseLine("DECK_APT_RETRY slow\r"))
        assertNotNull(AptProgress.parseLine("DECK_APT_RETRY slow\n"))
        assertNotNull(AptProgress.parseLine("DECK_APT_RETRY slow\r\n"))
        assertNull(AptProgress.parseLine("DECK_APT_RETRY slow\r\nDECK_APT_RETRY stalled"))
        assertNull(AptProgress.parseLine("DECK_APT_RETRY slow\rDECK_APT_RETRY stalled"))
        assertNull(AptProgress.parseLine("DECK_APT_RETRY slow\u0000"))
        assertNull(AptProgress.parseLine("DECK_APT_PROGRESS FETCH 1 2 0 1 0\nDECK_APT_FAIL integrity"))
    }

    @Test
    fun rejectsMalformedProgressLinesWithoutChangingState() {
        val previous = AptProgress.reduce(
            null,
            AptProgress.parseLine("DECK_APT_PROGRESS FETCH 100 1000 1 10 50"),
        )
        val malformed = listOf(
            "",
            "DECK_APT_PROGRESS",
            "DECK_APT_PROGRESS FETCH 100 1000 1 10",
            "DECK_APT_PROGRESS fetch 100 1000 1 10 50",
            "DECK_APT_PROGRESS SELFCHECK 100 1000 1 10 50",
            "DECK_APT_PROGRESS FETCH -2 1000 1 10 50",
            "DECK_APT_PROGRESS FETCH 100 -2 1 10 50",
            "DECK_APT_PROGRESS FETCH 100 1000 -1 10 50",
            "DECK_APT_PROGRESS FETCH 100 1000 11 10 50",
            "DECK_APT_PROGRESS FETCH 1001 1000 1 10 50",
            "DECK_APT_PROGRESS FETCH 100 1000 1 10 -2",
            "DECK_APT_PROGRESS FETCH 999999999999999999999999999999 1000 1 10 50",
            "DECK_APT_PROGRESS FETCH 100 1000 1 10 50 extra",
            "DECK_APT_PROGRESS  FETCH 100 1000 1 10 50",
            "DECK_APT_PROGRESS FETCH 100 1000 1 10 50 ",
            " DECK_APT_PROGRESS FETCH 100 1000 1 10 50",
            "deck_apt_progress FETCH 100 1000 1 10 50",
            "DECK_APT_PROGRESS FETCH +1 1000 1 10 50",
            "DECK_APT_PROGRESS FETCH 1.5 1000 1 10 50",
            "DECK_APT_PROGRESS FETCH 100 1000 1 10 50 trailing",
            "DECK_APT_PROGRESS FETCH 100 1000 1 10",
        )
        for (line in malformed) {
            val event = AptProgress.parseLine(line)
            assertNull("should reject: $line", event)
            assertSame(previous, AptProgress.reduce(previous, event))
        }
    }

    @Test
    fun duplicateAndOutOfOrderEventsDoNotDuplicateOrRegress() {
        val fetch = AptProgress.parseLine("DECK_APT_PROGRESS FETCH 500 1000 2 10 100")
        val first = AptProgress.reduce(null, fetch)
        val duplicate = AptProgress.reduce(first, fetch)
        assertEquals(first, duplicate)
        assertEquals(500L, duplicate.receivedBytes)
        assertEquals(2, duplicate.packagesDone)

        val stale = AptProgress.parseLine("DECK_APT_PROGRESS FETCH 400 1000 1 10 90")
        assertSame(first, AptProgress.reduce(first, stale))
    }

    @Test
    fun a7StageRegressionIsIgnored() {
        var state = AptProgress.reduce(null, AptProgress.parseLine("DECK_APT_PROGRESS PROBE 0 -1 0 -1 -1"))
        state = AptProgress.reduce(state, AptProgress.parseLine("DECK_APT_PROGRESS FETCH 1000 2000 1 2 500"))
        state = AptProgress.reduce(state, AptProgress.parseLine("DECK_APT_PROGRESS UNPACK 0 -1 1 2 -1"))
        assertEquals(AptProgress.Stage.UNPACK, state.stage)

        val regressed = AptProgress.reduce(state, AptProgress.parseLine("DECK_APT_PROGRESS FETCH 5000 9000 9 9 999"))
        assertSame(state, regressed)
        assertEquals(AptProgress.Stage.UNPACK, regressed.stage)
    }

    @Test
    fun changedPlanResetsBytesWithoutAccumulating() {
        val oldPlan = AptProgress.reduce(
            null,
            AptProgress.parseLine("DECK_APT_PROGRESS FETCH 900 1000 2 5 10"),
        )
        val newPlan = AptProgress.parseLine("DECK_APT_PROGRESS FETCH 100 2000 0 6 25")
        val state = AptProgress.reduce(oldPlan, newPlan)
        assertEquals(100L, state.receivedBytes)
        assertEquals(2000L, state.totalBytes)
        assertEquals(0, state.packagesDone)
        assertEquals(6, state.packagesTotal)
        assertEquals(25L, state.bytesPerSecond)
    }

    @Test
    fun retryReasonStaysWhileSlowAndClearsOnHealthyWindow() {
        val slow = AptProgress.reduce(
            null,
            AptProgress.parseLine("DECK_APT_PROGRESS FETCH 100 1000 0 5 1000"),
        )
        val retry = AptProgress.reduce(slow, AptProgress.parseLine("DECK_APT_RETRY slow"))
        assertEquals("slow", retry.retryReason)
        val stillSlow = AptProgress.reduce(
            retry,
            AptProgress.parseLine("DECK_APT_PROGRESS FETCH 200 1000 0 5 2000"),
        )
        assertEquals("slow", stillSlow.retryReason)
        val healthy = AptProgress.reduce(
            stillSlow,
            AptProgress.parseLine("DECK_APT_PROGRESS FETCH 400 1000 0 5 300000"),
        )
        assertNull(healthy.retryReason)
    }

    @Test
    fun failureIsStickyAndCannotBeBypassedByLaterProgress() {
        var state = AptProgress.reduce(null, AptProgress.parseLine("DECK_APT_PROGRESS FETCH 100 1000 0 5 90"))
        state = AptProgress.reduce(state, AptProgress.parseLine("DECK_APT_FAIL integrity"))
        assertEquals("integrity", state.failure)
        val bypass = AptProgress.reduce(
            state,
            AptProgress.parseLine("DECK_APT_PROGRESS VERIFY 1000 1000 5 5 0"),
        )
        assertSame(state, bypass)
        assertEquals("integrity", bypass.failure)
        assertEquals(AptProgress.Stage.FETCH, bypass.stage)
    }

    @Test
    fun advancingStageClearsRetryAndUsesTheNewStageCounters() {
        var state = AptProgress.reduce(
            null,
            AptProgress.parseLine("DECK_APT_PROGRESS FETCH 100 1000 0 5 80"),
        )
        state = AptProgress.reduce(state, AptProgress.parseLine("DECK_APT_RETRY slow"))
        val unpack = AptProgress.reduce(
            state,
            AptProgress.parseLine("DECK_APT_PROGRESS UNPACK 0 -1 0 5 -1"),
        )
        assertEquals(AptProgress.Stage.UNPACK, unpack.stage)
        assertEquals(0L, unpack.receivedBytes)
        assertNull(unpack.totalBytes)
        assertNull(unpack.retryReason)
        assertEquals(5, unpack.packagesTotal)
    }
}
