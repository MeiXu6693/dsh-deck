package com.meixu6693.dshdeck.core.sandbox

import com.meixu6693.dshdeck.core.workspace.NioFdSys
import com.meixu6693.dshdeck.core.workspace.WorkspaceFileGate
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class JanuxRuntimeTest {
    @get:Rule val temp = TemporaryFolder()

    private val store by lazy { temp.newFolder("janux-debian13-rootfs") }
    private val launcher by lazy { File(temp.root, "launcher") }
    private val runtime: GuestRuntime by lazy { JanuxRuntime(launcher, store, WorkspaceFileGate(NioFdSys)) }

    @Test fun filesAreBinarySafeAndExclusiveCreationNeverTruncates() {
        val bytes = byteArrayOf(0, -1, 10, 13)
        val path = "/workspace/a b"
        assertNull(runtime.readFile(store, path))
        runtime.writeFile(store, path, bytes, overwrite = false)
        assertThrows(IOException::class.java) { runtime.writeFile(store, path, byteArrayOf(), overwrite = false) }
        assertArrayEquals(bytes, runtime.readFile(store, path))
        runtime.writeSnapshotBatch(store, mapOf(path to byteArrayOf(1)))
        assertArrayEquals(byteArrayOf(1), runtime.readFile(store, path))
    }

    @Test fun aDifferentStoreOrSymlinkCannotRedirectGuestAccess() {
        val foreign = temp.newFolder("appine-debian13-rootfs")
        val original = File(foreign, "data").apply { writeText("keep") }
        Files.createSymbolicLink(File(store, "alias").toPath(), foreign.toPath())
        assertThrows(IllegalArgumentException::class.java) { runtime.readFile(foreign, "/data") }
        assertThrows(IOException::class.java) { runtime.readFile(store, "/../appine-debian13-rootfs/data") }
        assertThrows(IOException::class.java) { runtime.writeFile(store, "/alias/data", byteArrayOf()) }
        assertEquals("keep", original.readText())
    }

    @Test fun unsupportedCapabilitiesAndHostControlsFailClosed() {
        assertFalse(runtime.capabilities.interactiveShell)
        assertFalse(runtime.capabilities.phoneStorage)
        assertThrows(UnsupportedOperationException::class.java) {
            runBlocking { runtime.openShell(store, "/", 80, 24, emptyMap()) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { runtime.run(store, listOf("true"), "/", mapOf("ORONIX_TEST" to "1"), 1000) }
        }
    }

    // Only tests the CLI adapter with a local stand-in. No Janux binary or Android device required.
    private fun stub() {
        assumeTrue(File("/usr/bin/timeout").canExecute() && File("/bin/sh").canExecute())
        launcher.writeText("#!/bin/sh\nshift\nexec \"\$@\"\n")
        assumeTrue(launcher.setExecutable(true))
    }

    @Test fun onlyLiveProcessesAddNixMirrorsWithoutChangingRegistryOrKeys() = runBlocking {
        stub()
        suspend fun inspect(root: File): String {
            val result = runtime.run(root, listOf("/bin/sh", "-c", "echo \"\$NIX_CONFIG\""), root.path,
                GuestEnvironment.base(home = "/root", network = false), 5000)
            assertEquals(0, result.exitCode)
            return result.output.decodeToString().trim()
        }
        val live = inspect(store)
        assertTrue(live.contains("extra-substituters = https://"))
        assertTrue(live.contains("connect-timeout = 5"))
        assertTrue(live.contains("stalled-download-timeout = 20"))
        assertFalse("flake-registry" in live || "public-keys" in live || "require-sigs" in live)
        assertEquals("experimental-features = nix-command flakes", inspect(temp.newFolder(store.name + ".new")))
    }

    @Test fun argvAndGuestHomeSurviveEntryAndOutputIsBounded() = runBlocking {
        stub()
        val arg = "a b; echo unexpected"
        val env = GuestEnvironment.base(home = "/space home", network = false)
        val lines = mutableListOf<String>()
        val result = runtime.run(store, listOf("/bin/sh", "-c", "echo \"\$HOME\"; echo \"\$1\"", "--", arg),
            store.path, env, 5000, outputLimit = 4) { lines.add(it) }
        assertEquals(0, result.exitCode)
        assertEquals("/spa", result.output.decodeToString())
        assertTrue(result.droppedBytes > 0)
        assertEquals(listOf("/space home", arg), lines)
    }

    @Test fun longRunningProcessesKeepTheirStreamsAndSessionOwnershipSeparate() = runBlocking {
        stub()
        val guest = runtime.isolated()
        val echo = listOf("/bin/sh", "-c", "read line; echo \"\$line\"; echo detail >&2")
        guest.openProcess(store, echo, store.path, emptyMap()).use { process ->
            runtime.shutdownAll()
            process.stdin.write("example\n".encodeToByteArray())
            process.stdin.close()
            assertEquals("example", process.stdout.bufferedReader().readLine())
            assertEquals("detail", process.stderr.bufferedReader().readLine())
            assertEquals(0, process.exited.await())
        }
    }

    @Test fun bindingsApplyOnlyToTheRequestedProcess() = runBlocking {
        stub()
        launcher.writeText("#!/bin/sh\nprintf '%s\\n' \"\$@\"\n")
        val first = temp.newFolder("A 工作")
        val second = temp.newFolder("B")
        val mounts = listOf(GuestDirectory(first, "/workspace/one"), GuestDirectory(second, "/workspace/two", true))
        val args = listOf("true")
        assertTrue(runtime.capabilities.directoryBinds)
        runtime.openWithDirectories(store, args, "/", emptyMap(), mounts).use { process ->
            val actual = process.stdout.bufferedReader().readLines()
            assertEquals(listOf("-b", "$first:/workspace/one:ro", "-b", "$second:/workspace/two:rw", store.path), actual.take(5))
        }
        runtime.openProcess(store, args, "/", emptyMap()).use { process ->
            assertEquals(store.path, process.stdout.bufferedReader().readLines().first())
        }
        Unit
    }

    @Test fun rejectAmbiguousBindingsBeforeLaunching() {
        val source = temp.newFolder("x")
        for (target in listOf("/", "/workspace/:rw", "/workspace/../etc", "/workspace//dir", "relative")) {
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking {
                    runtime.openWithDirectories(store, listOf("true"), "/", emptyMap(), listOf(GuestDirectory(source, target)))
                }
            }
        }
    }
}
