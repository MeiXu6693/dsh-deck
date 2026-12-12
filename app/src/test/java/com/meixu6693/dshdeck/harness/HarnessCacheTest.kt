package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.core.cap.sandbox.RootfsExtractor
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class HarnessCacheTest {
    @Test fun removesOnlyStaleRuntimeCopiesWithoutFollowingLinks() {
        val cache = Files.createTempDirectory("cache-test").toFile()
        try {
            val now = System.currentTimeMillis()
            fun entry(name: String, marker: String = "android-session-publish.cjs", stale: Boolean = true): File =
                File(cache, name).apply {
                    mkdirs()
                    File(this, marker).writeText("fixture")
                    if (stale) check(setLastModified(now - 2 * 86_400_000L))
                }
            val other = entry("unrelated")
            val live = entry("deck-harness-1", stale = false)
            val stale = entry("deck-harness-2")
            val unknown = entry("deck-harness-3", "keep")
            val run = entry("bash-sandbox/run-4", "resolv.conf")
            val probe = entry("bash-sandbox/probe-5", "resolv.conf")
            Files.createSymbolicLink(File(cache, "deck-harness-6").toPath(), other.toPath())
            Files.createSymbolicLink(File(stale, "link").toPath(), other.toPath())
            check(stale.setLastModified(now - 2 * 86_400_000L))
            HarnessCache.collect(cache, now)
            for (item in listOf(stale, run, probe)) assertFalse(item.exists())
            for (item in listOf(live, other, unknown)) assertTrue(item.isDirectory)
            assertTrue(Files.isSymbolicLink(File(cache, "deck-harness-6").toPath()))
        } finally {
            RootfsExtractor.deleteTree(cache)
        }
    }
}
