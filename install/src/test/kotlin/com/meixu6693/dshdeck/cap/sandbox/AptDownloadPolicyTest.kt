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
    fun roundsRotateOnlyPrioritiesAndKeepAllNativeFallbacks() {
        val ranked = listOf("b", "a", "c", "a")
        assertEquals(listOf(listOf("b","a","c"),listOf("a","c","b"),listOf("c","b","a")),
            AptDownloadPolicy.rounds(ranked))
        assertEquals(4, AptDownloadPolicy.rounds(listOf("a","b","c","d","e")).size)
        assertEquals(listOf(listOf("a")), AptDownloadPolicy.rounds(listOf("a", "a")))
        assertTrue(AptDownloadPolicy.rounds(emptyList()).isEmpty())
    }
}
