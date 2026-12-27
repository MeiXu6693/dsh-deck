package com.meixu6693.dshdeck.cap.sandbox

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class JanuxClosureTest {
    private val manifest = File("src/janux/assets/janux/closure.json").readText()

    @Test fun signedClosureCoversAllBootstrapRoots() {
        val paths = JanuxClosure(manifest).items
        assertEquals(31, paths.size)
        assertEquals(52_189_089L, paths.sumOf { it.bytes })
        assertEquals(paths.size, paths.map { it.url }.toSet().size)
        for (item in paths) {
            assertEquals(3, item.sources.distinct().size)
            assertTrue(item.sources.all { it.startsWith("https://") && it.endsWith("/" + item.url) })
            assertEquals("https://cache.nixos.org/" + item.url, item.sources.last())
        }
        val script = File("src/main/java/com/meixu6693/dshdeck/cap/sandbox/JanuxBootstrap.kt").readText()
        val roots = Regex("/nix/store/([a-z0-9]{32}-[a-zA-Z0-9._+-]+)").findAll(script)
            .map { it.groupValues[1] }.toSet()
        assertEquals(5, roots.size)
        assertTrue(paths.map { it.store }.containsAll(roots))
    }

    @Test fun unsafePathsAndUnsignedRecordsFailBeforeAnyDownload() {
        for (changed in listOf(
            manifest.replaceFirst("URL: nar/", "URL: nar/../"),
            manifest.replaceFirst("StorePath: /nix/store/", "StorePath: /tmp/"),
            manifest.replaceFirst("Sig: cache.nixos.org-1:", "Sig: other:"),
            manifest.replaceFirst("References: ", "References: missing "),
        )) assertThrows(IllegalArgumentException::class.java) { JanuxClosure(changed) }
    }
}
