package com.meixu6693.dshdeck.core.sandbox

import com.meixu6693.dshdeck.core.workspace.NioFdSys
import com.meixu6693.dshdeck.core.workspace.WorkspaceFileGate
import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class JanuxDefaultsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val store by lazy { tmp.newFolder("r") }
    private val gate = WorkspaceFileGate(NioFdSys)
    private val rel = "usr/bin/bwrap"
    private val file by lazy { File(store, rel) }
    private val old = byteArrayOf(0, 1, -1)

    @Test fun missingOrCustomizedBubblewrapNeverLoadsTheBundledAsset() {
        fun checkSkipped() = assertTrue(upgradeLegacyBwrap(store, gate) { error("Unexpected replacement") })
        checkSkipped()
        assertFalse(file.exists())
        val customized = ByteArray(83_800) { it.toByte() }
        gate.replace(store, rel, customized, 493)
        checkSkipped()
        assertArrayEquals(customized, file.readBytes())
        val other = File(tmp.root, "other").toPath()
        Files.createLink(other, file.toPath())
        checkSkipped()
        assertTrue(Files.isSameFile(other, file.toPath()))
        Files.delete(file.toPath())
        Files.createSymbolicLink(file.toPath(), other)
        checkSkipped()
        assertTrue(Files.isSymbolicLink(file.toPath()))
        assertArrayEquals(customized, Files.readAllBytes(other))
    }

    @Test fun updateRetainsExecutableModeAndCanRetryAfterAnAssetFailure() {
        gate.replace(store, rel, old, 493)
        assertFalse(upgradeJanuxDefault(store, gate, "/$rel", 493, old.size) { throw IOException("Invalid asset") })
        assertArrayEquals(old, file.readBytes())
        val next = byteArrayOf(-1, 0, 0, 7)
        assertTrue(upgradeJanuxDefault(store, gate, "/$rel", 493, old.size) {
            assertArrayEquals(old, it)
            next
        })
        assertArrayEquals(next, file.readBytes())
        gate.openRead(store, rel).use { assertEquals(493, it.stat.mode and 0xfff) }
    }

    @Test fun preserveAnIdenticalReplacementOrSameSizeEditDuringUpgrade() {
        for (replace in listOf(true, false)) {
            gate.replace(store, rel, old, 493)
            val edit = old.reversedArray()
            assertFalse(upgradeJanuxDefault(store, gate, "/$rel", 493, old.size) {
                if (replace) gate.replace(store, rel, old, 493) else file.writeBytes(edit)
                byteArrayOf(42)
            })
            assertArrayEquals(if (replace) old else edit, file.readBytes())
            assertEquals(listOf("bwrap"), file.parentFile!!.list()!!.toList())
        }
    }
}
