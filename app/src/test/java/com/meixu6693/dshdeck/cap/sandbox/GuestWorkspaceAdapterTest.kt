package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.core.sandbox.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.io.File

class GuestWorkspaceAdapterTest {
    private class RecordingGuest : GuestRuntime {
        val storePaths = mutableSetOf<String>()
        val secrets = mutableMapOf<String, Int>()
        val spawned = mutableListOf<Pair<List<String>, Map<String, String>>>()
        override fun isolated() = error("Unexpected guest isolation")
        override fun shutdownAll() = Unit
        override fun importRootfs(store: File, archive: File) = error("Unexpected import")
        override fun writeFile(store: File, path: String, data: ByteArray, mode: Int, overwrite: Boolean) {
            storePaths += path
            if (path.startsWith("/tmp/.deck-phone-secret-")) secrets[path] = data.size
        }
        override fun readFile(store: File, path: String): ByteArray? = null

        override suspend fun run(
            store: File, argv: List<String>, cwd: String, env: Map<String, String>,
            timeoutMs: Long, onStarted: () -> Unit, outputLimit: Int, onProgress: ((String) -> Unit)?,
        ): GuestCommandOutcome {
            onStarted()
            return GuestCommandOutcome(0, ByteArray(0), 0L, false, 0L)
        }

        override suspend fun openProcess(
            store: File, argv: List<String>, cwd: String, env: Map<String, String>,
        ): GuestProcess {
            spawned += argv to env
            throw java.io.IOException("Stop at process startup")
        }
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
            val driver = RecordingGuest()
            val notices = mutableListOf<Int>()
            val runtime = driver
            val workspace = SandboxWorkspace(dirs, runtime) { notices.add(it) }
            val sandbox = AndroidSandbox(dirs, { com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus.Ready(false) },
                { emptyList() }, guest = runtime, work = workspace)
            // Deliberately stop at the native process boundary. DSH itself is a device test.
            assertThrows(java.io.IOException::class.java) {
                runBlocking {
                    sandbox.openProcess("c:harness-host", listOf("/usr/bin/node", "bin.js"), "/workspace",
                        emptyMap(), harnessConfig = null, dshHome = true, sharedHarnessWorkspaces = true)
                }
            }
            assertTrue("/usr/bin/node" in driver.spawned.last().first)
            assertEquals(listOf(1), notices)
            assertTrue("/workspace/c-old/4096" in driver.storePaths)
            assertFalse(driver.storePaths.any { it.startsWith("/opt/deck-dsh-home") })
            assertFalse(driver.storePaths.any { it.endsWith("/archive") || it.endsWith("/link") })
            val env = driver.spawned.last().second
            assertTrue(env["HOME"] == "/opt/deck-dsh-home")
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
            val driver = RecordingGuest()
            val runtime = driver
            val workspace = SandboxWorkspace(dirs, runtime)
            val file = dirs.work.resolve("c-shared/draft")
            file.parentFile.mkdirs()
            file.writeText("original")
            workspace.begin()
            assertTrue("/workspace/c-shared/draft" in driver.storePaths)
            driver.storePaths.clear()
            val path = "/tmp/.deck-phone-secret-sdk.json"
            val adapter = AndroidSandbox(dirs, { com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus.Ready(false) },
                { emptyList() }, guest = runtime, work = workspace)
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
