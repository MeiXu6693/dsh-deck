package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.core.cap.sandbox.RootfsExtractor
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** One app process owns all Deck hosts. Sweep once, before its first host is created.
 * Normal shutdown removes directories immediately. A process death can leave them behind. */
internal object HarnessCache {
    private var swept = false
    private const val DAY = 24 * 60 * 60 * 1000L
    private val host = Regex("deck-harness-[0-9]+")
    private val state = Regex("(?:run|probe)-[0-9]+")

    @Synchronized
    fun create(cache: File): File {
        if (!swept) {
            swept = true
            collect(cache, System.currentTimeMillis())
        }
        return Files.createTempDirectory(cache.toPath(), "deck-harness-").toFile()
    }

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
