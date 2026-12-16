package com.meixu6693.dshdeck.core.net

import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadMirrorTest {
    @Test
    fun npmRegistriesAreUsedOnlyForInstallFallbacks() {
        assertEquals(
            listOf(DownloadMirror.NPM_MIRROR, DownloadMirror.NPM_OFFICIAL),
            DownloadMirror.NPM_REGISTRIES,
        )
    }

    @Test
    fun probeRanksFastestWorkingMirrorFirst() {
        assertEquals(
            listOf("fast", "slow", "failed"),
            DownloadMirror.ranked(
                listOf(
                    MirrorProbe("slow", bytes = 1_000, millis = 1_000),
                    MirrorProbe("failed", bytes = 0, millis = 100),
                    MirrorProbe("fast", bytes = 2_000, millis = 100),
                ),
            ),
        )
    }
}
