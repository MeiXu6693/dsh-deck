package com.meixu6693.dshdeck.core.sandbox

import com.meixu6693.dshdeck.core.net.DownloadMirror
import com.meixu6693.dshdeck.core.workspace.FdSys
import com.meixu6693.dshdeck.core.workspace.NioFdSys
import com.meixu6693.dshdeck.core.workspace.OpenFd
import com.meixu6693.dshdeck.core.workspace.OpenHow
import com.meixu6693.dshdeck.core.workspace.WorkspaceFileGate
import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class JanuxNixConfigTest {
    @get:Rule val tmp = TemporaryFolder()
    private val gate = WorkspaceFileGate(NioFdSys)
    private val live by lazy { tmp.newFolder("r") }
    private val runtime by lazy { JanuxRuntime(File(tmp.root, "unused"), live, gate) }
    private val path = "/etc/nix/nix.conf"
    private val legacy = "max-jobs = 0\nrequire-sigs = true\n".encodeToByteArray()

    @Test fun bootstrapIsLocalAndFreshAndUpgradedStoresGetTheSameDefaults() {
        val staged = tmp.newFolder("r.new")
        JanuxNixConfig.bootstrap(runtime, staged)
        val initial = runtime.readFile(staged, path)!!.decodeToString()
        assertTrue("substituters = file:///tmp/deck-cache" in initial)
        assertTrue("require-sigs = true" in initial)
        assertFalse("https://" in initial || "include" in initial)

        JanuxNixConfig.finishBootstrap(runtime, staged)
        val expected = runtime.readFile(staged, path)!!
        val lines = expected.decodeToString().trimEnd().lines()
        assertTrue("extra-substituters = " + DownloadMirror.nixExtraStores in lines)
        assertTrue("download-attempts = 3" in lines)
        assertTrue("max-jobs = 0" in lines)
        assertFalse(lines.any { it.startsWith("substituters =") || "/tmp/deck-cache" in it })
        assertEquals("!include /etc/nix/nix.local.conf", lines.last())

        val local = "/etc/nix/nix.local.conf"
        val custom = "connect-timeout = 9\n".encodeToByteArray()
        runtime.writeFile(live, path, legacy, 420)
        runtime.writeFile(live, local, custom)
        assertTrue(JanuxNixConfig.upgradeLegacy(live, gate))
        assertArrayEquals(expected, runtime.readFile(live, path))
        assertArrayEquals(custom, runtime.readFile(live, local))
    }

    @Test fun missingManualPrivateAndLinkedConfigurationsAreLeftAlone() {
        val file = File(live, "etc/nix/nix.conf")
        JanuxNixConfig.upgradeLegacy(live, gate)
        assertFalse(file.exists())
        val edited = legacy.decodeToString().replace('0', '1').encodeToByteArray()
        runtime.writeFile(live, path, edited, 420)
        JanuxNixConfig.upgradeLegacy(live, gate)
        assertArrayEquals(edited, file.readBytes())
        runtime.writeFile(live, path, legacy, 384)
        JanuxNixConfig.upgradeLegacy(live, gate)
        assertArrayEquals(legacy, file.readBytes())

        runtime.writeFile(live, path, legacy, 420)
        val other = File(tmp.root, "original").toPath()
        Files.createLink(other, file.toPath())
        JanuxNixConfig.upgradeLegacy(live, gate)
        assertTrue(Files.isSameFile(other, file.toPath()))
        Files.delete(file.toPath())
        Files.createSymbolicLink(file.toPath(), other)
        JanuxNixConfig.upgradeLegacy(live, gate)
        assertTrue(Files.isSymbolicLink(file.toPath()))
        assertArrayEquals(legacy, Files.readAllBytes(other))
    }

    @Test fun failedOrRacingUpgradeNeverPublishesOverAnEdit() {
        runtime.writeFile(live, path, legacy, 420)
        val file = File(live, "etc/nix/nix.conf")
        val fault = WorkspaceFileGate(object : FdSys by NioFdSys {
            var writes = 0
            override fun openFile(dir: OpenFd, name: String, how: OpenHow): OpenFd {
                if (how == OpenHow.CREATE_NEW) {
                    if (++writes == 1) throw IOException("Disk full")
                    file.writeText("custom\n")
                }
                return NioFdSys.openFile(dir, name, how)
            }
        })
        assertFalse(JanuxNixConfig.upgradeLegacy(live, fault))
        assertArrayEquals(legacy, file.readBytes())
        assertFalse(JanuxNixConfig.upgradeLegacy(live, fault))
        assertEquals("custom\n", file.readText())
        assertEquals(listOf("nix.conf"), file.parentFile!!.list()!!.toList())
    }
}
