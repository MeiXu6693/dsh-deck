package com.meixu6693.dshdeck.core.sandbox

import com.meixu6693.dshdeck.core.workspace.NioFdSys
import com.meixu6693.dshdeck.core.workspace.SandboxError
import com.meixu6693.dshdeck.core.workspace.WorkspaceFileGate
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.TreeMap

/** Snapshot / writeback / conflict / revoke / quota tests with an in-memory store file surface. */
class AppineWorkspaceTest {
    @Test
    fun compareAgainstLiveStoreAndRepairChangedAndMissingFiles() {
        val batch = mapOf("same" to byteArrayOf(1), "changed" to byteArrayOf(2), "missing" to byteArrayOf(3))
        val written = mutableListOf<String>()
        writeChangedFiles(batch, { if (it == "missing") null else byteArrayOf(1) }) { path, bytes ->
            assertArrayEquals(batch[path], bytes)
            written += path
        }
        assertEquals(listOf("changed", "missing"), written)
    }

    private val CORE_GATE = WorkspaceFileGate(NioFdSys)
    private class FakeStoreFs : WorkspaceStoreFs {
        val files = TreeMap<String, ByteArray>()
        var links: List<String> = emptyList()
        var failReads: Set<String> = emptySet()
        var listSupported = true
        val batches = mutableListOf<Int>()
        var failBatch = 0
        override suspend fun writeBatch(store: File, batch: Map<String, ByteArray>) {
            batches += batch.size
            if (batches.size == failBatch) throw IOException("batch failure")
            super.writeBatch(store, batch)
        }
        override suspend fun write(store: File, path: String, bytes: ByteArray, mode: Int) { files[path] = bytes.copyOf() }
        override suspend fun read(store: File, path: String): ByteArray? {
            if (path in failReads) throw IOException("read failed")
            return files[path]?.copyOf()
        }
        override suspend fun list(store: File, root: String): StoreListing? {
            if (!listSupported) return null
            val prefix = root.trimEnd('/') + "/"
            return StoreListing(files.keys.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }.sorted(), links)
        }
    }

    private class FailingBackend(private val delegate: WorkspaceBackend, private val failOn: String) : WorkspaceBackend by delegate {
        override fun write(rel: String, bytes: ByteArray) {
            if (rel == failOn) throw SandboxError("workspace_write_failed", "simulated write failure", true)
            delegate.write(rel, bytes)
        }
    }

    private fun fixture(): Triple<File, FakeStoreFs, AppineWorkspace> {
        val root = Files.createTempDirectory("workspace-host").toFile()
        File(root, "sub").mkdirs()
        File(root, "a.txt").writeText("one")
        File(root, "empty.txt").writeBytes(ByteArray(0))
        File(root, "sub/b.txt").writeText("two")
        val backend = LocalWorkspaceBackend("domain-a", root, CORE_GATE, writable = true)
        val fs = FakeStoreFs()
        val store = Files.createTempDirectory("workspace-store").toFile()
        val workspace = AppineWorkspace("domain-a", backend, store, fs)
        return Triple(root, fs, workspace)
    }

    @Test
    fun snapshotAndWritebackCoversCreateModifyDeleteAndEmpty() = runBlocking {
        val (root, fs, workspace) = fixture()
        workspace.open()
        workspace.snapshot()
        assertEquals("one", String(fs.files.getValue("/workspace/a.txt")))
        assertEquals(0, fs.files.getValue("/workspace/empty.txt").size)
        // guest modifies, deletes and creates files
        fs.files["/workspace/a.txt"] = "ONE".toByteArray()
        fs.files.remove("/workspace/sub/b.txt")
        fs.files["/workspace/new.txt"] = "new".toByteArray()
        workspace.commit()
        assertEquals("ONE", File(root, "a.txt").readText())
        assertFalse(File(root, "sub/b.txt").exists())
        assertEquals("new", File(root, "new.txt").readText())
        assertEquals(0, File(root, "empty.txt").length())
    }

    @Test
    fun hostChangeAfterSnapshotIsAConflictAndKeepsOriginal() = runBlocking {
        val (root, fs, workspace) = fixture()
        workspace.open()
        workspace.snapshot()
        File(root, "a.txt").writeText("host-change")
        fs.files["/workspace/new.txt"] = "guest".toByteArray()
        val error = assertThrows(SandboxError::class.java) { runBlocking { workspace.commit() } }
        assertEquals("workspace_conflict", error.code)
        assertEquals("host-change", File(root, "a.txt").readText())
        assertFalse(File(root, "new.txt").exists())
    }

    @Test
    fun revokedAuthorizationRejectsCommitAndSnapshot(): Unit = runBlocking {
        val root = Files.createTempDirectory("workspace-revoke").toFile()
        File(root, "a.txt").writeText("one")
        var valid = true
        val backend = LocalWorkspaceBackend("domain-r", root, CORE_GATE, writable = true) { valid }
        val fs = FakeStoreFs()
        val workspace = AppineWorkspace("domain-r", backend, Files.createTempDirectory("ws-store").toFile(), fs)
        workspace.open()
        workspace.snapshot()
        fs.files["/workspace/a.txt"] = "guest".toByteArray()
        valid = false
        val error = assertThrows(SandboxError::class.java) { runBlocking { workspace.commit() } }
        assertEquals("workspace_revoked", error.code)
        assertEquals("one", File(root, "a.txt").readText())
        workspace.revoke()
        assertThrows(SandboxError::class.java) { runBlocking { workspace.snapshot() } }
    }

    @Test
    fun guestSymlinkIsRejectedAndOriginalKept() = runBlocking {
        val (root, fs, workspace) = fixture()
        workspace.open(); workspace.snapshot()
        fs.files["/workspace/a.txt"] = "changed".toByteArray()
        fs.links = listOf("evil")
        val error = assertThrows(SandboxError::class.java) { runBlocking { workspace.commit() } }
        assertEquals("link_not_allowed", error.code)
        assertEquals("one", File(root, "a.txt").readText())
    }

    @Test
    fun readFailureIsNotConfusedWithMissingAndKeepsOriginal() = runBlocking {
        val (root, fs, workspace) = fixture()
        workspace.open(); workspace.snapshot()
        fs.files["/workspace/a.txt"] = "changed".toByteArray()
        fs.failReads = setOf("/workspace/a.txt")
        val error = assertThrows(SandboxError::class.java) { runBlocking { workspace.commit() } }
        assertEquals("workspace_read_failed", error.code)
        assertEquals("one", File(root, "a.txt").readText())
    }

    @Test
    fun failedWriteRollsBackEarlierFiles() = runBlocking {
        val root = Files.createTempDirectory("workspace-rollback").toFile()
        File(root, "a.txt").writeText("A")
        File(root, "b.txt").writeText("B")
        val backend = FailingBackend(LocalWorkspaceBackend("domain-b", root, CORE_GATE, writable = true), "b.txt")
        val fs = FakeStoreFs()
        val journal = File(root.parentFile, "rollback-journal.json")
        val workspace = AppineWorkspace("domain-b", backend, Files.createTempDirectory("ws-store").toFile(), fs, journal = journal)
        workspace.open(); workspace.snapshot()
        fs.files["/workspace/a.txt"] = "A2".toByteArray()
        fs.files["/workspace/b.txt"] = "B2".toByteArray()
        val error = assertThrows(SandboxError::class.java) { runBlocking { workspace.commit() } }
        assertEquals("workspace_write_failed", error.code)
        assertEquals("A", File(root, "a.txt").readText())
        assertEquals("B", File(root, "b.txt").readText())
        assertFalse(journal.exists())
    }

    @Test
    fun quotaAndAllocatorLimitsRejectWithoutTouchingHost() = runBlocking {
        val root = Files.createTempDirectory("workspace-quota").toFile()
        File(root, "a.txt").writeText("12345")
        val backend = LocalWorkspaceBackend("domain-q", root, CORE_GATE, writable = true)
        val fs = FakeStoreFs()
        val workspace = AppineWorkspace("domain-q", backend, Files.createTempDirectory("ws-store").toFile(), fs, maxBytes = 3)
        workspace.open()
        val error = assertThrows(SandboxError::class.java) { runBlocking { workspace.snapshot() } }
        assertEquals("quota_exceeded", error.code)
        assertTrue(fs.files.isEmpty())
        assertEquals("12345", File(root, "a.txt").readText())
    }

    @Test
    fun invalidRelativePathsRejectedEverywhere() {
        for (path in listOf("", "/etc/passwd", "../x", "a/../b", "a//b", "a\\b", "a\u0000b", "a/\u0001b")) {
            assertThrows(SandboxError::class.java) { WorkspacePaths.normalize(path) }
        }
        assertEquals("a/b.txt", WorkspacePaths.normalize("a/b.txt"))
        assertEquals("/workspace/a/b.txt", WorkspacePaths.join("/workspace", "a/b.txt"))
    }

    @Test
    fun hostSymlinkInAuthorizedFolderIsRejected() = runBlocking {
        val root = Files.createTempDirectory("workspace-link").toFile()
        File(root, "a.txt").writeText("one")
        Files.createSymbolicLink(File(root, "link").toPath(), File(root, "a.txt").toPath())
        val backend = LocalWorkspaceBackend("domain-l", root, CORE_GATE, writable = true)
        val workspace = AppineWorkspace("domain-l", backend, Files.createTempDirectory("ws-store").toFile(), FakeStoreFs())
        workspace.open()
        val error = assertThrows(SandboxError::class.java) { runBlocking { workspace.snapshot() } }
        assertEquals("link_not_allowed", error.code)
    }

    @Test
    fun privateSnapshotsKeepRegularFilesAndLeaveLegacyLinksOnHost() = runBlocking {
        for (domain in listOf("app-work", "harness-home")) {
            val root = Files.createTempDirectory("deck-private").toFile()
            val outside = Files.createTempDirectory("deck-outside")
            val external = Files.write(outside.resolve("sensitive"), byteArrayOf(42))
            val profile = File(root, "profiles/web").apply { mkdirs() }
            val config = File(profile, "config.json").apply { writeText("original") }
            val links = mapOf(
                "file" to external, "directory" to outside,
                "dangling" to outside.resolve("missing"), "internal" to config.toPath(),
                "cycle" to root.toPath(),
            )
            for ((name, target) in links) Files.createSymbolicLink(profile.toPath().resolve(name), target)
            val backend = LocalWorkspaceBackend(domain, root, CORE_GATE, writable = true, privateSnapshot = true)
            val fs = FakeStoreFs()
            val workspace = AppineWorkspace(domain, backend, Files.createTempDirectory("store").toFile(), fs)
            workspace.open()
            workspace.snapshot()
            val path = "/workspace/profiles/web/config.json"
            assertEquals(setOf(path), fs.files.keys)
            fs.files[path] = "updated".toByteArray()
            workspace.commit()
            assertEquals("updated", config.readText())
            workspace.snapshot()
            for ((name, target) in links) {
                assertEquals(target, Files.readSymbolicLink(profile.toPath().resolve(name)))
            }
            assertEquals(42, Files.readAllBytes(external).single().toInt())
        }
    }

    @Test
    fun privateWritebackCannotReplaceOrTraverseOmittedLinks() = runBlocking {
        val root = Files.createTempDirectory("private-host").toFile()
        val outside = Files.createTempDirectory("outside")
        val target = Files.write(outside.resolve("original"), "safe".toByteArray())
        val link = Files.createSymbolicLink(root.toPath().resolve("link"), target)
        Files.createSymbolicLink(root.toPath().resolve("dir"), outside)
        val backend = LocalWorkspaceBackend("app-work", root, CORE_GATE, writable = true, privateSnapshot = true)
        val fs = FakeStoreFs()
        val workspace = AppineWorkspace("app-work", backend, Files.createTempDirectory("store").toFile(), fs)
        workspace.open()
        workspace.snapshot()
        for (name in listOf("link", "dir/original")) {
            fs.files.clear()
            fs.files["/workspace/a"] = byteArrayOf(1)
            fs.files["/workspace/$name"] = byteArrayOf(2)
            assertThrows(SandboxError::class.java) { runBlocking { workspace.commit() } }
            assertFalse(File(root, "a").exists())
            assertThrows(SandboxError::class.java) { backend.write(name, byteArrayOf(3)) }
            assertEquals(target, Files.readSymbolicLink(link))
            assertEquals("safe", String(Files.readAllBytes(target)))
        }
        fs.files.clear()
        fs.links = listOf("new-link")
        val error = assertThrows(SandboxError::class.java) { runBlocking { workspace.commit() } }
        assertEquals("link_not_allowed", error.code)
    }

    @Test
    fun privateSnapshotBeyondExternalLimitRoundTripsInBatches(): Unit = runBlocking {
        val root = Files.createTempDirectory("large-private").toFile()
        try {
            val count = LocalWorkspaceBackend.MAX_FILES + 1
            repeat(count) { File(root, "$it.txt").writeText(it.toString()) }
            val external = LocalWorkspaceBackend("external", root, CORE_GATE, writable = true)
            assertEquals("quota_exceeded", assertThrows(SandboxError::class.java) { external.list() }.code)
            val backend = LocalWorkspaceBackend("app-work", root, CORE_GATE, writable = true, privateSnapshot = true)
            val fs = FakeStoreFs()
            val workspace = AppineWorkspace("app-work", backend, root, fs)
            workspace.open()
            workspace.snapshot()
            assertEquals(count, fs.files.size)
            assertTrue(fs.batches.all { it in 1..64 })
            assertEquals(count, fs.batches.sum())
            fs.files["/workspace/4096.txt"] = "updated".toByteArray()
            workspace.commit()
            assertEquals("updated", File(root, "4096.txt").readText())
            assertEquals("1", File(root, "1.txt").readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun privateSnapshotChecksQuotaAndRejectsCommitAfterPartialBatch(): Unit = runBlocking {
        val root = Files.createTempDirectory("private-batch").toFile()
        val backend = LocalWorkspaceBackend("harness-home", root, CORE_GATE, writable = true, privateSnapshot = true)
        val fs = FakeStoreFs()
        val workspace = AppineWorkspace("harness-home", backend, root, fs, maxBytes = 2L shl 20)
        File(root, "a").writeBytes(ByteArray(2 shl 20))
        val b = File(root, "b").apply { writeText("b") }
        workspace.open()
        assertEquals("quota_exceeded", assertThrows(SandboxError::class.java) { runBlocking { workspace.snapshot() } }.code)
        assertTrue(fs.files.isEmpty())
        b.delete()
        workspace.snapshot()
        File(root, "a").writeBytes(ByteArray((2 shl 20) - 1))
        b.writeText("b")
        repeat(64) { File(root, "c$it").createNewFile() }
        fs.failBatch = fs.batches.size + 2
        assertEquals("workspace_write_failed", assertThrows(SandboxError::class.java) { runBlocking { workspace.snapshot() } }.code)
        assertEquals("workspace_conflict", assertThrows(SandboxError::class.java) { runBlocking { workspace.commit() } }.code)
        assertEquals("b", b.readText())
        root.deleteRecursively()
    }

    @Test
    fun privateCachesAndHardLinksStayOnHostAndProfileDependenciesRoundTrip(): Unit = runBlocking {
        val root = Files.createTempDirectory("private-home").toFile()
        val cache = File(root, ".local/share/pnpm/store/key").apply { parentFile.mkdirs(); writeText("original") }
        val module = File(root, "profiles/web/node_modules/plugin/index.js").apply { parentFile.mkdirs(); writeText("js") }
        val linked = File(root, "linked").apply { writeText("protected") }
        Files.createLink(root.toPath().resolve("other"), linked.toPath())
        val backend = LocalWorkspaceBackend("harness-home", root, CORE_GATE, writable = true, privateSnapshot = true)
        val fs = FakeStoreFs()
        val workspace = AppineWorkspace("harness-home", backend, root, fs)
        workspace.open()
        workspace.snapshot()
        val path = "/workspace/profiles/web/node_modules/plugin/index.js"
        assertEquals(setOf(path), fs.files.keys)
        fs.files[path] = "updated".toByteArray()
        fs.files["/workspace/.local/share/pnpm/store/key"] = "guest".toByteArray()
        workspace.commit()
        assertEquals("original", cache.readText())
        assertEquals("updated", module.readText())
        fs.files["/workspace/linked"] = "guest".toByteArray()
        assertThrows(SandboxError::class.java) { runBlocking { workspace.commit() } }
        assertEquals("protected", linked.readText())
        root.deleteRecursively()
    }

    @Test
    fun privateOversizeFileIsNotReadAndCannotBeReplacedOnWriteback(): Unit = runBlocking {
        for (domain in listOf("app-work", "harness-home")) {
            val root = Files.createTempDirectory("large-file").toFile()
            try {
                val archive = File(root, "archive")
                val size = LocalWorkspaceBackend.MAX_FILE_BYTES + 1
                java.io.RandomAccessFile(archive, "rw").use { it.setLength(size); it.write(42) }
                val config = File(root, "settings.json").apply { writeText("old") }
                val fs = FakeStoreFs()
                val notices = mutableListOf<Int>()
                val backend = LocalWorkspaceBackend(domain, root, CORE_GATE, writable = true, privateSnapshot = true)
                val workspace = AppineWorkspace(domain, backend, root, fs, onPrivateOverflow = { notices.add(it) })
                workspace.open()
                workspace.snapshot()
                assertEquals(listOf(1), notices)
                assertEquals(setOf("/workspace/settings.json"), fs.files.keys)
                // Even a stale guest entry or a new subtree at this path is ignored before read.
                fs.failReads = setOf("/workspace/archive", "/workspace/archive/child")
                fs.failReads.forEach { fs.files[it] = "stale".toByteArray() }
                fs.files["/workspace/settings.json"] = "new".toByteArray()
                workspace.commit()
                assertEquals("new", config.readText())
                assertEquals(size, archive.length())
                assertEquals(42, archive.inputStream().use { it.read() })
                archive.writeText("fits")
                assertEquals("workspace_conflict", assertThrows(SandboxError::class.java) {
                    runBlocking { workspace.commit() }
                }.code)
                fs.files.remove("/workspace/archive/child")
                fs.failReads = emptySet()
                workspace.snapshot()
                assertEquals("fits", fs.files.getValue("/workspace/archive").decodeToString())
                fs.files["/workspace/archive"] = "ok".toByteArray()
                workspace.commit()
                assertEquals("ok", archive.readText())
                assertEquals(listOf(1), notices)
            } finally {
                root.deleteRecursively()
            }
        }
    }

    @Test
    fun privateBudgetKeepsSmallerFilesAndProtectsDeferredFiles(): Unit = runBlocking {
        val root = Files.createTempDirectory("private-budget").toFile()
        try {
            val archive = File(root, "a").apply { writeText("1234") }
            File(root, "b").writeText("12")
            File(root, "c").writeText("123")
            File(root, "d").writeText("12")
            val backend = LocalWorkspaceBackend("app-work", root, CORE_GATE, writable = true, privateSnapshot = true)
            val fs = FakeStoreFs()
            val notices = mutableListOf<Int>()
            val workspace = AppineWorkspace("app-work", backend, root, fs, maxBytes = 4,
                onPrivateOverflow = { notices.add(it) })
            workspace.open()
            workspace.snapshot()
            assertEquals(listOf(2), notices)
            assertEquals(setOf("/workspace/b", "/workspace/d"), fs.files.keys)
            fs.files["/workspace/a"] = "x".toByteArray()
            fs.files["/workspace/b"] = "xy".toByteArray()
            workspace.commit()
            assertEquals("1234", archive.readText())
            assertEquals("xy", File(root, "b").readText())
            fs.files["/workspace/new"] = "x".toByteArray()
            assertEquals("quota_exceeded", assertThrows(SandboxError::class.java) {
                runBlocking { workspace.commit() }
            }.code)
            assertFalse(File(root, "new").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun externalOversizeFileStillFailsEvenWithNotification(): Unit = runBlocking {
        val root = Files.createTempDirectory("external-oversize").toFile()
        try {
            java.io.RandomAccessFile(File(root, "large"), "rw").use {
                it.setLength(LocalWorkspaceBackend.MAX_FILE_BYTES + 1)
            }
            val fs = FakeStoreFs()
            val backend = LocalWorkspaceBackend("external", root, CORE_GATE, writable = true)
            val workspace = AppineWorkspace("external", backend, root, fs,
                onPrivateOverflow = { error("external grants must never allow partial import") })
            workspace.open()
            assertEquals("file_too_large", assertThrows(SandboxError::class.java) {
                runBlocking { workspace.snapshot() }
            }.code)
            assertTrue(fs.files.isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun privateSnapshotStillRejectsSymlinkRoot() {
        val root = Files.createTempDirectory("base")
        val link = Files.createSymbolicLink(root.resolve("root"), Files.createTempDirectory("elsewhere"))
        val backend = LocalWorkspaceBackend("app-work", link.toFile(), CORE_GATE, writable = true, privateSnapshot = true)
        assertEquals("link_not_allowed", assertThrows(SandboxError::class.java) { backend.list() }.code)
    }

    @Test
    fun journalRecoversInterruptedWriteback() = runBlocking {
        val root = Files.createTempDirectory("workspace-journal").toFile()
        File(root, "a.txt").writeText("host-new")
        val journal = File(root.parentFile, "journal-${System.nanoTime()}.json")
        journal.writeText(
            """{"domain":"domain-j","version":1,"entries":[{"path":"a.txt","existed":true,"base64":"b2xk"}]}"""
        )
        val backend = LocalWorkspaceBackend("domain-j", root, CORE_GATE, writable = true)
        val workspace = AppineWorkspace("domain-j", backend, Files.createTempDirectory("ws-store").toFile(), FakeStoreFs(), journal = journal)
        workspace.open()
        assertEquals("old", File(root, "a.txt").readText())
        assertFalse(journal.exists())
    }

    @Test
    fun differentDomainsCannotShareWritableStore() {
        val store = Files.createTempDirectory("shared-store").toFile()
        val registry = AppineWorkspaceRegistry()
        registry.bind("domain-one", store, writable = true)
        val error = assertThrows(SandboxError::class.java) { registry.bind("domain-two", store, writable = true) }
        assertEquals("store_conflict", error.code)
        registry.bind("domain-two", store, writable = false)
        registry.revoke("domain-one")
        registry.bind("domain-two", store, writable = true)
    }

    @Test
    fun storeListingUnsupportedIsReportedInsteadOfFakingSuccess() = runBlocking {
        val (root, fs, workspace) = fixture()
        fs.listSupported = false
        workspace.open(); workspace.snapshot()
        val error = assertThrows(SandboxError::class.java) { runBlocking { workspace.commit() } }
        assertEquals("provider_unsupported", error.code)
        assertEquals("one", File(root, "a.txt").readText())
        assertNull(fs.files["/workspace/never"])
    }

    @Test fun corruptRecoveryRetainsJournalAndHostData() {
        val root = Files.createTempDirectory("recovery").toFile()
        val host = File(root, "a").apply { writeText("current") }
        val journal = File.createTempFile("recovery", ".json")
        journal.writeText("""{"domain":"d","entries":[{"path":"a","existed":false},{"path":"b","existed":true}]}""")
        val backend = LocalWorkspaceBackend("d",root,CORE_GATE,writable=true)
        val workspace = AppineWorkspace("d",backend,root,FakeStoreFs(),journal=journal)
        assertThrows(Exception::class.java) { runBlocking { workspace.open() } }
        assertEquals("current",host.readText())
        assertTrue(journal.isFile)
    }

    @Test fun restoreFailurePreservesJournalForRetry() {
        val root = Files.createTempDirectory("recover-retry").toFile()
        val host = File(root, "a").apply { writeText("current") }
        val journal = File.createTempFile("recover-retry", ".json")
        journal.writeText("""{"domain":"d","entries":[{"path":"a","existed":true,"base64":"b2xk"}]}""")
        val backend = LocalWorkspaceBackend("d",root,CORE_GATE,writable=true)
        val workspace = AppineWorkspace("d",FailingBackend(backend,"a"),root,FakeStoreFs(),journal=journal)
        assertThrows(SandboxError::class.java) { runBlocking { workspace.open() } }
        assertEquals("current",host.readText())
        assertTrue(journal.isFile)
        runBlocking { AppineWorkspace("d",backend,root,FakeStoreFs(),journal=journal).open() }
        assertEquals("old",host.readText())
        assertFalse(journal.exists())
    }
}
