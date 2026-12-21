package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.core.sandbox.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

/** Tests the Appine execution adapter against a scripted driver (no native library on JVM). */
class AppineRuntimeTest {
    private class FakeDriver : AppineDriver {
        val storePaths = mutableSetOf<String>()
        val secrets = mutableMapOf<String, Int>()
        var stopBeforeNode = false
        val spawned = mutableListOf<Triple<String, List<String>, List<String>>>()
        private val nextId = AtomicInteger(1)
        private val nextConsole = AtomicInteger(0)

        override fun importRootfs(store: String, tarball: String) = error("Unexpected rootfs import")
        override fun start(store: String, tier: Int, gpu: Boolean) = nextId.getAndIncrement().toLong()
        override fun openConsole(machine: Long, rows: Int, cols: Int): Int = nextConsole.getAndIncrement()
        override fun spawn(machine: Long, console: Int, program: String, argv: Array<String>, env: Array<String>): Int {
            spawned += Triple(program, argv.toList(), env.toList())
            if (stopBeforeNode && "/usr/bin/node" in argv) return -1
            return nextId.getAndIncrement()
        }
        override fun writeFile(store: String, path: String, data: ByteArray, mode: Int, overwrite: Boolean, uid: Int, gid: Int) {
            storePaths += path
            if (path.startsWith("/tmp/.deck-phone-secret-")) secrets[path] = data.size
        }
        override fun readFile(store: String, path: String): ByteArray? = null
        override fun write(machine: Long, console: Int, input: ByteArray, offset: Int, count: Int) = count
        override fun resize(machine: Long, console: Int, rows: Int, cols: Int) = Unit
        override fun closeConsole(machine: Long, console: Int) = Unit
        override fun read(machine: Long, console: Int, buffer: ByteArray) = -1
        override fun waitFor(machine: Long, pid: Int) = 0
        override fun stop(machine: Long) = Unit
    }

    @Test
    fun dshHomeModeUsesTheStoreWithoutMirroringHostFiles(): Unit = runBlocking {
        val temp = Files.createTempDirectory("upgrade").toFile()
        try {
            val dirs = SandboxDirs(temp.resolve("sandbox"), temp.resolve("lib"),
                JVM_GATE, com.meixu6693.dshdeck.core.workspace.SandboxTree())
            dirs.rootfs.mkdirs()
            val work = dirs.work.resolve("c-old").apply { mkdirs() }
            repeat(4097) { work.resolve("$it").writeText("file") }
            val large = work.resolve("archive")
            java.io.RandomAccessFile(large, "rw").use { it.setLength((64L shl 20) + 1) }
            Files.createSymbolicLink(work.resolve("link").toPath(), large.toPath())
            val driver = FakeDriver().apply { stopBeforeNode = true }
            val notices = mutableListOf<Int>()
            val runtime = AppineRuntime(driver)
            val workspace = SandboxWorkspace(dirs, runtime) { notices.add(it) }
            val sandbox = AndroidSandbox(dirs, { com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus.Ready(false) },
                { emptyList() }, appine = runtime, work = workspace)
            // Deliberately stop at the native process boundary. DSH itself is a device test.
            assertThrows(java.io.IOException::class.java) {
                runBlocking {
                    sandbox.openProcess("c:harness-host", listOf("/usr/bin/node", "bin.js"), "/workspace",
                        emptyMap(), harnessConfig = null, dshHome = true, sharedHarnessWorkspaces = true)
                }
            }
            assertTrue("/usr/bin/node" in driver.spawned.last().second)
            assertEquals(listOf(1), notices)
            assertTrue("/workspace/c-old/4096" in driver.storePaths)
            assertFalse(driver.storePaths.any { it.startsWith("/opt/deck-dsh-home") })
            assertFalse(driver.storePaths.any { it.endsWith("/archive") || it.endsWith("/link") })
            val env = driver.spawned.last().third
            assertTrue(env.any { it == "HOME=/opt/deck-dsh-home" })
        } finally {
            temp.deleteRecursively()
        }
    }


    @Test fun separateAdaptersKeepTheLiveGuestCopyAndCleanFailedStartupFiles(): Unit = runBlocking {
        val root = Files.createTempDirectory("sessions").toFile()
        try {
            val dirs = SandboxDirs(root.resolve("sandbox"), root.resolve("lib"),
                JVM_GATE, com.meixu6693.dshdeck.core.workspace.SandboxTree())
            dirs.rootfs.mkdirs()
            val driver = FakeDriver().apply { stopBeforeNode = true }
            val runtime = AppineRuntime(driver)
            val workspace = SandboxWorkspace(dirs, runtime)
            val file = dirs.work.resolve("c-shared/draft")
            file.parentFile.mkdirs()
            file.writeText("original")
            workspace.begin()
            assertTrue("/workspace/c-shared/draft" in driver.storePaths)
            driver.storePaths.clear()
            val path = "/tmp/.deck-phone-secret-sdk.json"
            val adapter = AndroidSandbox(dirs, { com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus.Ready(false) },
                { emptyList() }, appine = runtime, work = workspace)
            assertThrows(java.io.IOException::class.java) {
                runBlocking {
                    adapter.openProcess("c:shared", listOf("/usr/bin/node"), "/workspace", emptyMap(),
                        harnessConfig = null, startupFiles = mapOf(path to byteArrayOf(1)))
                }
            }
            assertFalse("/workspace/c-shared/draft" in driver.storePaths)
            assertEquals(0, driver.secrets.getValue(path))
            workspace.end(writeBack = false)
            workspace.begin()
            assertTrue("/workspace/c-shared/draft" in driver.storePaths)
            workspace.end(writeBack = false)
        } finally { root.deleteRecursively() }
    }
}
