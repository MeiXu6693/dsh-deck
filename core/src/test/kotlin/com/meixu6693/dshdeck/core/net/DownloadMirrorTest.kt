package com.meixu6693.dshdeck.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadMirrorTest {
    @Test
    fun guestToolsGetTheNpmMirrorEnvironment() {
        assertEquals(DownloadMirror.NPM_MIRROR, DownloadMirror.environment["npm_config_registry"])
        assertEquals(
            listOf(DownloadMirror.NPM_MIRROR, DownloadMirror.NPM_OFFICIAL),
            DownloadMirror.NPM_REGISTRIES,
        )
        assertTrue(
            DownloadMirror.shellExports()
                .contains("export npm_config_registry='${DownloadMirror.NPM_MIRROR}'"),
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
