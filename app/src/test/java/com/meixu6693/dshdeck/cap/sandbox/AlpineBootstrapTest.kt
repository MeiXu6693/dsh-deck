package com.meixu6693.dshdeck.cap.sandbox

import java.io.File
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class AlpineBootstrapTest {
    @Test
    fun resumedDownloadMustMatchTotalAndHash() {
        val part = File.createTempFile("base", ".part")
        val digest = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        try {
            val download = AlpineArchive(part, 3L, digest)
            assertFalse(download.verified())
            assertThrows(IOException::class.java) { download.receive(200, null, "a".byteInputStream()) }
            assertEquals(1L, part.length())
            assertThrows(IOException::class.java) { download.receive(206, "bytes 0-1/3", "bc".byteInputStream()) }
            assertEquals("a", part.readText())
            download.receive(206, "bytes 1-2/3", "bc".byteInputStream())
            assertTrue(download.verified())
            assertThrows(IOException::class.java) { download.receive(200, null, "bad".byteInputStream()) }
            assertFalse(part.exists())
            assertThrows(IOException::class.java) { download.receive(200, null, "abcd".byteInputStream()) }
            assertFalse(part.exists())
            part.writeText("a")
            download.receive(200, null, "abc".byteInputStream())
            assertTrue(download.verified())
        } finally {
            part.delete()
        }
    }
}
