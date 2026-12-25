package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.core.cap.sandbox.RootfsExtractor
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** Sweep legacy staging directories left by earlier releases. */
internal object HarnessCache {
    private const val DAY = 24 * 60 * 60 * 1000L
    private val host = Regex("deck-harness-[0-9]+")
    private val state = Regex("(?:run|probe)-[0-9]+")

    internal fun collect(cache: File, now: Long) {
        fun sweep(parent: File, pattern: Regex, marker: String) {
            if (!Files.isDirectory(parent.toPath(), NOFOLLOW_LINKS)) return
            for (dir in parent.listFiles().orEmpty()) {
                if (!pattern.matches(dir.name) || !Files.isDirectory(dir.toPath(), NOFOLLOW_LINKS)) continue
                if (dir.lastModified() !in 1..(now - DAY)) continue
                if (!Files.isRegularFile(File(dir, marker).toPath(), NOFOLLOW_LINKS)) continue
                runCatching { RootfsExtractor.deleteTree(dir) }
            }
        }
        if (!Files.isDirectory(cache.toPath(), NOFOLLOW_LINKS)) return
        sweep(cache, host, "android-session-publish.cjs")
        sweep(File(cache, "bash-sandbox"), state, "resolv.conf")
    }
}
