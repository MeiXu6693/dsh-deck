package com.meixu6693.dshdeck.cap.sandbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AptDownloadPolicyTest {
    private fun sample(
        mirror: String,
        bytes: Long,
        millis: Long,
        valid: Boolean = true,
    ) = AptMirrorSample(mirror, bytes, millis, valid)

    @Test
    fun ranksByMeasuredPayloadRateAndKeepsManifestOrderOnTie() {
        val ranked = AptDownloadPolicy.rank(
            listOf(
                sample("https://a.example", 64L * 1024, 1000),
                sample("https://b.example", 2L * 1024 * 1024, 1000),
                sample("https://c.example", 0, 1000),
                sample("https://d.example", 2L * 1024 * 1024, 1000),
                sample("https://e.example", 1024, 1000, valid = false),
                sample("https://f.example", 1024, -1),
            ),
        )
        assertEquals(
            listOf(
                "https://b.example",
                "https://d.example",
                "https://a.example",
                "https://c.example",
                "https://e.example",
                "https://f.example",
            ),
            ranked,
        )
    }

    @Test
    fun a1RankingUsesRealPackageSampleNotTheIndexOrder() {
        val samples = listOf(
            // Index probe was fast for A, but the real .deb sample is slow.
            sample("https://mirror-a.example", 32L * 1024, 500),
            // B had a normal index, yet its real .deb sample is fast.
            sample("https://mirror-b.example", 512L * 1024, 256),
        )
        assertEquals("https://mirror-b.example", AptDownloadPolicy.rank(samples).first())
    }

    @Test
    fun nextMirrorStartsAtTheRankedBestAndAllowsOnlyThreeSwitches() {
        val ranked = listOf("https://a.example", "https://b.example", "https://c.example", "https://d.example")
        assertEquals(AptDecision.Try("https://a.example", 1), AptDownloadPolicy.nextMirror(emptyList(), ranked, 1_800_000))

        val afterA = listOf(AptAttempt("https://a.example", AptAttemptReason.SLOW))
        assertEquals(AptDecision.Try("https://b.example", 2), AptDownloadPolicy.nextMirror(afterA, ranked, 1_700_000))

        val afterB = afterA + AptAttempt("https://b.example", AptAttemptReason.STALLED)
        assertEquals(AptDecision.Try("https://c.example", 3), AptDownloadPolicy.nextMirror(afterB, ranked, 1_600_000))

        val afterC = afterB + AptAttempt("https://c.example", AptAttemptReason.NETWORK)
        assertEquals(AptDecision.Try("https://d.example", 4), AptDownloadPolicy.nextMirror(afterC, ranked, 1_500_000))

        val afterD = afterC + AptAttempt("https://d.example", AptAttemptReason.SLOW)
        assertEquals(AptDecision.ContinueSlow("https://d.example", 4), AptDownloadPolicy.nextMirror(afterD, ranked, 1_400_000))

        val afterDNetwork = afterC + AptAttempt("https://d.example", AptAttemptReason.NETWORK)
        assertEquals(AptDecision.Exhausted(4), AptDownloadPolicy.nextMirror(afterDNetwork, ranked, 1_400_000))
    }

    @Test
    fun a3SlowWithoutAnyBetterCandidateContinuesTheSingleSource() {
        val ranked = listOf("https://only.example")
        val attempts = listOf(AptAttempt("https://only.example", AptAttemptReason.SLOW))
        assertEquals(
            AptDecision.ContinueSlow("https://only.example", 1),
            AptDownloadPolicy.nextMirror(attempts, ranked, 1_000_000),
        )
        assertEquals(
            AptDecision.Exhausted(1),
            AptDownloadPolicy.nextMirror(
                listOf(AptAttempt("https://only.example", AptAttemptReason.STALLED)),
                ranked,
                1_000_000,
            ),
        )
        assertEquals(
            AptDecision.Exhausted(1),
            AptDownloadPolicy.nextMirror(
                listOf(AptAttempt("https://only.example", AptAttemptReason.NETWORK)),
                ranked,
                1_000_000,
            ),
        )
    }

    @Test
    fun a4BudgetExhaustionAndEmptyListsAreTerminal() {
        assertEquals(
            AptDecision.BudgetExhausted(0),
            AptDownloadPolicy.nextMirror(emptyList(), listOf("https://a.example"), 0),
        )
        assertEquals(
            AptDecision.BudgetExhausted(1),
            AptDownloadPolicy.nextMirror(
                listOf(AptAttempt("https://a.example", AptAttemptReason.NETWORK)),
                listOf("https://a.example", "https://b.example"),
                -1,
            ),
        )
        assertEquals(AptDecision.Exhausted(0), AptDownloadPolicy.nextMirror(emptyList(), emptyList(), 1000))
    }

    @Test
    fun duplicateRankedMirrorsNeverProduceInfiniteSwitches() {
        val ranked = listOf("https://a.example", "https://a.example", "https://b.example")
        val attempts = listOf(AptAttempt("https://a.example", AptAttemptReason.SLOW))
        assertEquals(
            AptDecision.Try("https://b.example", 2),
            AptDownloadPolicy.nextMirror(attempts, ranked, 1000),
        )
        val exhausted = attempts + AptAttempt("https://b.example", AptAttemptReason.SLOW)
        assertEquals(
            AptDecision.ContinueSlow("https://b.example", 2),
            AptDownloadPolicy.nextMirror(exhausted, ranked, 1000),
        )
    }

    @Test
    fun slowAndStalledThresholdsUseTheDeclaredBoundaries() {
        assertTrue(AptDownloadPolicy.isSlowWindow(128L * 1024 - 1, 1000))
        assertFalse(AptDownloadPolicy.isSlowWindow(128L * 1024, 1000))
        assertFalse(AptDownloadPolicy.isSlowWindow(129L * 1024, 1000))
        assertFalse(AptDownloadPolicy.isSlowWindow(128L * 1024, 0))
        assertTrue(AptDownloadPolicy.isStalled(30_000))
        assertFalse(AptDownloadPolicy.isStalled(29_999))
        assertEquals(128L * 1024, AptDownloadPolicy.SLOW_BYTES_PER_SECOND)
        assertEquals(3, AptDownloadPolicy.MAX_SWITCHES)
    }
}
