package com.meixu6693.dshdeck.cap.sandbox

import org.junit.Assert.*
import org.junit.Test

class JanuxProgressTest {
    @Test fun apkShowsCurrentPackageWithoutPrematureCompletion() {
        val p = JanuxProgress.parse(RuntimeProgress(attempt = 2), "(5/5) Installing git (2.47)")
        assertEquals("git", p.currentPackage)
        assertEquals(80, p.percent)
        assertEquals(2, p.attempt)
        assertEquals(RuntimeStage.UNPACK, p.stage)
        assertSame(p, JanuxProgress.parse(p, "WARNING: https://example.invalid"))
    }

    @Test fun nixOnlyExposesThePackageAndUsesReportedTotals() {
        val p = JanuxProgress.parse(RuntimeProgress(), "these 31 paths will be fetched (50 MiB):")
        val line = "copying path '/nix/store/45i9s963l6gyajpvxl3h1331jskbz6n7-nodejs-slim-26.15.0' from 'https://example.invalid'..."
        val first = JanuxProgress.parse(p, line)
        assertEquals(31, first.packagesTotal)
        assertEquals(1, first.packagesDone)
        assertEquals("nodejs-slim-26.15.0", first.currentPackage)
        assertNull(JanuxProgress.parse(RuntimeProgress(), line).percent)
    }
}
