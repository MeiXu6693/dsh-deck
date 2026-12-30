package com.meixu6693.dshdeck.core.sandbox

import com.meixu6693.dshdeck.core.net.LocalHosts
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GuestRuntimeCoreTest {
    @Test
    fun environmentRejectsReservedAndInvalidValues() {
        val base = GuestEnvironment.base(network = false)
        assertTrue(base.containsKey("PATH"))
        assertFalse(base.containsKey("npm_config_registry"))
        assertFalse(base.keys.any { it.lowercase() in setOf("http_proxy", "https_proxy", "all_proxy") })
        assertEquals(
            "https://mirror.example.test",
            GuestEnvironment.base(network = false, extra = mapOf("npm_config_registry" to "https://mirror.example.test"))["npm_config_registry"],
        )
        assertThrows(IllegalArgumentException::class.java) { GuestEnvironment.base(network = false, extra = mapOf("PATH" to "/x")) }
        assertThrows(IllegalArgumentException::class.java) { GuestEnvironment.base(network = false, extra = mapOf("1BAD" to "x")) }
        assertThrows(IllegalArgumentException::class.java) { GuestEnvironment.base(network = false, extra = mapOf("OK" to "a\u0000b")) }
        assertTrue(GuestEnvironment.base(network = false, extra = mapOf("HOME" to "/workspace")).getValue("HOME") == "/workspace")
        val proxied = GuestEnvironment.base(network = true, proxy = "http://127.0.0.1:8080")
        assertEquals("http://127.0.0.1:8080", proxied["HTTP_PROXY"])
        assertEquals(LocalHosts.NO_PROXY, proxied["NO_PROXY"])
        assertFalse(GuestEnvironment.base(network = false, proxy = "http://x").containsKey("HTTP_PROXY"))
    }

    @Test
    fun outputIsBoundedAndDroppedBytesCounted() {
        val collector = BoundedOutput(8)
        collector.append("abcdef".toByteArray(), 6)
        collector.append("ghijkl".toByteArray(), 6)
        val (bytes, dropped) = collector.snapshot()
        assertEquals("abcdefgh", String(bytes))
        assertEquals(4L, dropped)
    }

    @Test fun directoryListingRequiresCompleteUnambiguousData() {
        fun list(text: String) = parseStoreListing(text.toByteArray())
        val valid = list("FILES\u0000./a b\u0000OTHER\u0000END\u0000")
        assertEquals(listOf("a b"), valid.files)
        assertFalse(valid.confirmsDeletion)
        for (bad in listOf("", "FILES\u0000OTHER\u0000", "FILES\u0000./x\u0000./x\u0000OTHER\u0000END\u0000")) {
            assertThrows(java.io.IOException::class.java) { list(bad) }
        }
    }

    @Test fun progressPreservesUtf8AcrossReadsAndTheFinalPartialLine() {
        val first = "x".repeat(4095) + "你"
        val bytes = (first + "\r\n完成").toByteArray()
        val lines = mutableListOf<String>()
        val collector = BoundedOutput(8192)
        bytes.inputStream().use { input ->
            collectOutput(collector, { lines += it }) { input.read(it) }
        }
        assertEquals(listOf(first, "完成"), lines)
        assertTrue(bytes.contentEquals(collector.snapshot().first))
    }
}
