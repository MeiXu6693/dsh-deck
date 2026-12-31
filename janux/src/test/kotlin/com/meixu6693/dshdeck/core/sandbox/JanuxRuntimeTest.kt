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

    private val store by lazy { temp.newFolder("r") }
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

    @Test fun workspacePreparationUsesTheFileGateWithoutAProcess() = runBlocking {
        repeat(2) { runtime.ensureWorkspaceDirectory(store, "/workspace/project/sub dir") }
        assertTrue(File(store, "workspace/project/sub dir").isDirectory)
        val outside = temp.newFolder("outside")
        Files.createSymbolicLink(File(store, "workspace/link").toPath(), outside.toPath())
        for (path in listOf("/workspace/link/new", "/workspace/../wrong", "/workspace2", "/tmp")) {
            assertThrows(Exception::class.java) { runBlocking { runtime.ensureWorkspaceDirectory(store, path) } }
        }
        assertFalse(File(outside, "new").exists())
        assertFalse(File(store, "wrong").exists())
        assertFalse(launcher.exists())
    }

    @Test fun typedListingKeepsUnusualNamesAndRejectsIncompleteRecords() {
        fun parse(text: String, dropped: Long = 0, exit: Int = 0, expired: Boolean = false) = parseJanuxListing(
            GuestCommandOutcome(exit, text.encodeToByteArray(), dropped, expired, 1),
        )
        val valid = "ENTRIES\u0000f./a b\u0000l./link\u0000f./目录/x\u0000p./pipe\u0000END\u0000"
        val listing = parse(valid)
        assertEquals(listOf("a b", "目录/x"), listing.files)
        assertEquals(listOf("link", "pipe"), listing.links)
        assertFalse(listing.confirmsDeletion)
        assertTrue(parse("ENTRIES\u0000END\u0000").files.isEmpty())
        for (text in listOf("", valid.dropLast(1), valid.replace("l./link", "l./a b"),
            valid.replace("p./pipe", "p/pipe"), valid.replace("pipe\u0000", "pipe"))) {
            assertThrows(IOException::class.java) { parse(text) }
        }
        assertThrows(IOException::class.java) { parse(valid, dropped = 1) }
        assertThrows(IOException::class.java) { parse(valid, exit = 1) }
        assertThrows(IOException::class.java) { parse(valid, expired = true) }
    }

    @Test fun partialOrDamagedArchiveNeverReplacesThePreviousFile() {
        val staged = temp.newFolder(store.name + ".new")
        val target = "/tmp/deck-cache/nar/archive"
        val archive = temp.newFile("archive.part").apply { writeBytes(ByteArray(180_123) { it.toByte() }) }
        val sha = WorkspacePaths.sha256File(archive)
        val size = archive.length()
        runtime.writeFile(staged, target, "existing".encodeToByteArray())
        for ((length, digest) in listOf(size - 1 to sha, size to "0".repeat(64))) {
            assertThrows(ArchiveMismatchException::class.java) {
                runtime.writeVerifiedArchive(staged, target, archive, length, digest)
            }
            assertEquals("existing", runtime.readFile(staged, target)!!.decodeToString())
            assertEquals(listOf("archive"), File(staged, "tmp/deck-cache/nar").list()!!.toList())
        }
        runtime.writeVerifiedArchive(staged, target, archive, size, sha)
        assertArrayEquals(archive.readBytes(), runtime.readFile(staged, target))
        assertThrows(IllegalArgumentException::class.java) {
            runtime.writeVerifiedArchive(store, target, archive, size, sha)
        }
    }

    @Test fun aDifferentStoreOrSymlinkCannotRedirectGuestAccess() {
        val foreign = temp.newFolder("other-store")
        val original = File(foreign, "data").apply { writeText("keep") }
        Files.createSymbolicLink(File(store, "alias").toPath(), foreign.toPath())
        assertThrows(IllegalArgumentException::class.java) { runtime.readFile(foreign, "/data") }
        assertThrows(IOException::class.java) { runtime.readFile(store, "/../other-store/data") }
        assertThrows(IOException::class.java) { runtime.writeFile(store, "/alias/data", byteArrayOf()) }
        assertEquals("keep", original.readText())
    }

    @Test fun reservedHostControlsFailClosed() {
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { runtime.run(store, listOf("true"), "/", mapOf("ORONIX_TEST" to "1"), 1000) }
        }
    }

    // Only tests the CLI adapter with a local stand-in. No Janux binary or Android device required.
    private fun stub() {
        assumeTrue(File("/usr/bin/timeout").canExecute() && File("/bin/sh").canExecute())
        launcher.writeText("#!/bin/sh\n[ \"\$1\" = --fake-root ] || exit 2\nshift 2\nexec \"\$@\"\n")
        assumeTrue(launcher.setExecutable(true))
    }

    @Test fun entryKeepsGuestDefaultsAndRequiresTheRequestedDirectory() = runBlocking {
        stub()
        val env = mapOf("NIX_CONFIG" to "host", "ANDROID_ROOT" to "/system", "TMP" to "/host",
            "BOOTCLASSPATH" to "host", "DSH_HOME" to "/opt/dsh")
        val shell = listOf("/bin/sh", "-c",
            "echo \"\$USER|\$HOME|\$TMPDIR|\$TERM|\$DSH_HOME|\$NIX_CONFIG\$ANDROID_ROOT\$TMP\$BOOTCLASSPATH\"")
        val result = runtime.run(store, shell, store.path, env, 5000)
        assertEquals(0, result.exitCode)
        assertEquals("root|/root|/tmp|xterm-256color|/opt/dsh|", result.output.decodeToString().trim())
        val missing = runtime.run(store, listOf("true"), File(store, "gone").path, env, 5000)
        assertEquals(125, missing.exitCode)
    }

    @Test fun onlyLiveStoresUpgradeNixDefaultsAndNeitherProcessNeedsHostConfig() = runBlocking {
        stub()
        val staged = temp.newFolder(store.name + ".new")
        val path = "/etc/nix/nix.conf"
        val legacy = "max-jobs = 0\nrequire-sigs = true\n".encodeToByteArray()
        for (root in listOf(staged, store)) {
            runtime.writeFile(root, path, legacy, 420)
            val result = runtime.run(root, listOf("/bin/sh", "-c", "echo \"\$NIX_CONFIG\""), root.path,
                GuestEnvironment.base(home = "/root", network = false), 5000)
            assertEquals(0, result.exitCode)
            assertTrue(result.output.decodeToString().isBlank())
        }
        assertArrayEquals(legacy, runtime.readFile(staged, path))
        val live = runtime.readFile(store, path)!!.decodeToString()
        assertTrue(live.contains("experimental-features = nix-command flakes"))
        assertTrue(live.contains("extra-substituters = https://"))
        assertTrue(live.contains("connect-timeout = 5"))
        assertTrue(live.contains("stalled-download-timeout = 20"))
        assertTrue(live.contains("require-sigs = true"))
        assertFalse("flake-registry" in live || "public-keys" in live || "require-sigs = false" in live)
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
        runtime.openWithDirectories(store, args, "/", emptyMap(), mounts).use { process ->
            val actual = process.stdout.bufferedReader().readLines()
            assertEquals(listOf("--fake-root", "-b", "$first:/workspace/one:ro", "-b", "$second:/workspace/two:rw",
                store.path), actual.take(6))
        }
        runtime.openProcess(store, args, "/", emptyMap()).use { process ->
            assertEquals(listOf("--fake-root", store.path), process.stdout.bufferedReader().readLines().take(2))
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
