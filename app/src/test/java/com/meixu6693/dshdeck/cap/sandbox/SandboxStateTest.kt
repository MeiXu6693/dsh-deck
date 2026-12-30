package com.meixu6693.dshdeck.cap.sandbox

import org.junit.Rule
import com.meixu6693.dshdeck.i18n.ChineseTexts
import com.meixu6693.dshdeck.core.workspace.SandboxTree
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SandboxStateTest {
    @get:Rule val texts = ChineseTexts()

    private val tmp: File = Files.createTempDirectory("sandbox-state").toFile()
    private val dirs = SandboxDirs(File(tmp, "files/sandbox"), File(tmp, "lib"), JVM_GATE, SandboxTree())
    private fun state(abis: List<String> = listOf("arm64-v8a")) =
        SandboxState(dirs, File(tmp, "files/sandbox-settings.json"), abis = { abis })

    @Test
    fun networkDefaultsOn() {
        val s = state()
        assertTrue(s.networkAllowed)
        assertEquals(SandboxStatus.NotInstalled, s.status.value)
        s.networkAllowed = false
        assertFalse("persisted", state().networkAllowed)
    }

    @Test
    fun notArm64IsUnsupported() {
        assertTrue(state(listOf("x86_64")).status.value is SandboxStatus.Unsupported)
    }

    @Test
    fun unfinishedInstallIsNotReady() {
        val s = state()
        assertNull(s.completedStep())
        s.markStep(InstallStep.Extract)
        // 进程在安装中途被杀:重新读取时不能是就绪
        val again = state()
        assertEquals(InstallStep.Extract, again.completedStep())
        assertTrue(again.status.value is SandboxStatus.Broken)
    }

    @Test
    fun onlyAPublishedCurrentImageCanSurviveMissingProgress() {
        dirs.rootfs.mkdirs()
        val marker = File(dirs.root, "runtime-installed.json")
        val backend = BundledRuntime.backend
        val valid = """{"backend":"${backend.id}","version":"${BundledRuntime.VERSION}","sha256":"${BundledRuntime.SHA256}","${backend.digestKey}":"${BundledRuntime.ENGINE_SHA256}","installedAt":123}"""
        assertTrue(state().status.value is SandboxStatus.Broken)
        marker.writeText(valid)
        assertEquals(SandboxStatus.Ready(true), state().status.value)
        val pending = File(dirs.root, "import-rootfs.sha256").apply { writeText("incomplete") }
        assertTrue(state().status.value is SandboxStatus.Broken)
        assertTrue(pending.delete())
        state().markStep(InstallStep.Done, BundledRuntime.VERSION)
        for (damaged in listOf(
            valid.replace(BundledRuntime.SHA256, "0".repeat(64)),
            valid.replace(BundledRuntime.VERSION, "older"),
            valid.replace("installedAt", "missing"),
        )) {
            marker.writeText(damaged)
            assertTrue(state().status.value is SandboxStatus.Broken)
        }
        marker.writeText(valid)
        state().markBroken("failed")
        assertEquals(SandboxStatus.Broken("failed"), state().status.value)
        state().resetting()
        assertFalse(marker.exists())
        assertTrue(state().status.value is SandboxStatus.Broken)
    }
}
