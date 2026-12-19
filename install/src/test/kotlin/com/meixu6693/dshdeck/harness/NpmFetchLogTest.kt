package com.meixu6693.dshdeck.harness

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NpmFetchLogTest {
    @Test fun countsCompletedFetchesOnceAndTracksUnpackedDirectoriesSeparately() {
        val log = NpmFetchLog("registry.npmmirror.com")
        val base = "https://registry.npmmirror.com"
        assertTrue(log.record("npm http fetch GET 200 $base/@deepseek-ai%2Fdsh 42ms (cache miss)"))
        assertTrue(log.record("npm http cache $base/@deepseek-ai%2Fdsh 9ms (cache hit)"))
        assertTrue(log.record("npm http fetch GET 200 $base/pkg/-/pkg-1.0.0.tgz 14ms (cache miss)"))
        assertTrue(log.record("npm http fetch GET 304 $base/pkg/-/pkg-1.0.0.tgz 12ms (cache revalidated)"))
        assertEquals(NpmInstallProgress("registry.npmmirror.com", 1, 1, 2), log.snapshot(2))
    }

    @Test fun ignoresFailedFetchesAndWarnings() {
        val log = NpmFetchLog("registry.npmjs.org")
        assertFalse(log.record("npm http fetch GET 500 https://registry.npmjs.org/pkg 18ms"))
        assertFalse(log.record("npm warn deprecated pkg@1.0.0: use another package"))
        assertFalse(log.snapshot(0).hasActivity)
    }

    @Test fun recordsOnlyKnownNativeTimersAndNoArguments() {
        val log = NpmFetchLog("https://registry.npmjs.org")
        for (line in listOf("npm timing idealTree Completed in 485ms",
            "npm timing reify:unpack Completed in 2700ms", "npm timing reify:loadTrees Completed in 140ms",
            "npm timing reifyNode:node_modules/private Completed in 23ms",
            "npm timing idealTree Completed in -1ms", "npm timing reify Completed in 9ms trailing")) {
            assertFalse(log.record(line))
        }
        assertEquals(mapOf("idealTree" to 485L, "reify:unpack" to 2700L, "reify:loadTrees" to 140L), log.timings())
    }
}
