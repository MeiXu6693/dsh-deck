package com.meixu6693.dshdeck.core.sandbox

import com.meixu6693.dshdeck.core.cap.sandbox.FolderEntry
import com.meixu6693.dshdeck.core.cap.sandbox.FolderFiles
import com.meixu6693.dshdeck.core.cap.sandbox.FolderPage
import com.meixu6693.dshdeck.core.workspace.NioFdSys
import com.meixu6693.dshdeck.core.workspace.FdSys
import com.meixu6693.dshdeck.core.workspace.OpenFd
import com.meixu6693.dshdeck.core.workspace.OpenHow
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
        val reads = mutableListOf<String>()
        val writes = mutableListOf<String>()
        var failBatch = 0
        override suspend fun writeBatch(store: File, batch: Map<String, ByteArray>) {
            batches += batch.size
            if (batches.size == failBatch) throw IOException("batch failure")
            super.writeBatch(store, batch)
        }
        override suspend fun write(store: File, path: String, bytes: ByteArray, mode: Int) {
            writes += path
            files[path] = bytes.copyOf()
        }
        override suspend fun read(store: File, path: String): ByteArray? {
            reads += path
            if (path in failReads) throw IOException("read failed")
            return files[path]?.copyOf()
        }
        override suspend fun discardSnapshot(store: File, root: String, expected: Map<String, WorkspaceSnapshotFile>) {
            for ((rel, entry) in expected) {
                val path = WorkspacePaths.join(root, rel)
                val current = files[path] ?: continue
                if (WorkspacePaths.sha256(current) != entry.sha256) throw IOException("Guest changed")
                files.remove(path)
            }
        }
        override suspend fun list(store: File, root: String): StoreListing? {
            if (!listSupported) return null
            val prefix = root.trimEnd('/') + "/"
            return StoreListing(files.keys.filter { it.startsWith(prefix) }.map { it.removePrefix(prefix) }.sorted(), links, confirmsDeletion = true)
        }
    }

    private class FailingBackend(private val delegate: WorkspaceBackend, private val failOn: String) : WorkspaceBackend by delegate {
        override fun write(rel: String, bytes: ByteArray) {
            if (rel == failOn) throw SandboxError("workspace_write_failed", "simulated write failure", true)
            delegate.write(rel, bytes)
        }
    }

    /** Counts gate-level file reads so tests can prove unchanged host content is not reopened. */
    private class CountingFdSys(root: File, private val delegate: FdSys = NioFdSys) : FdSys by delegate {
        private val rootReal = root.toPath().toRealPath()
        val reads = mutableListOf<String>()
        override fun openFile(dir: OpenFd, name: String, how: OpenHow): OpenFd {
            if (how == OpenHow.READ) {
                val target = java.nio.file.Paths.get(dir.realPath()).resolve(name)
                val rel = runCatching { rootReal.relativize(target).toString() }.getOrNull() ?: name
                reads += rel
            }
            return delegate.openFile(dir, name, how)
        }
    }

    private class NoStampBackend(private val delegate: WorkspaceBackend) : WorkspaceBackend by delegate {
        val reads = mutableListOf<String>()
        override fun list(): List<WorkspaceEntry> = delegate.list().map { it.copy(stamp = null) }
        override fun read(rel: String): ByteArray? {
            reads += rel
            return delegate.read(rel)
        }
        override fun entryStamp(rel: String): String? = null
    }

    private class MemoryFolders : FolderFiles {
        val files = linkedMapOf("/r/a.txt" to "one".toByteArray(), "/r/b.txt" to "two".toByteArray())
        var readCount = 0

        override fun list(path: String?): FolderPage {
            if (path == null) return FolderPage(listOf(FolderEntry("/r", "r", true, true)))
            val prefix = path.trimEnd('/') + "/"
            val entries = files.keys.filter { it.startsWith(prefix) }.mapNotNull { full ->
                val rest = full.removePrefix(prefix)
                if ('/' in rest) null else FolderEntry(full, rest, false, true, files.getValue(full).size.toLong())
            }
            return FolderPage(entries)
        }

        override fun read(path: String): ByteArray {
            readCount++
            return files[path] ?: throw SandboxError("file_not_found", "missing", true)
        }

        override fun write(path: String, content: ByteArray, expectedHash: String?, append: Boolean): ByteArray {
            val old = files[path]
            if (old != null && (expectedHash == null || FolderFiles.hash(old) != expectedHash)) {
                throw SandboxError("file_changed", "changed", true)
            }
            if (old == null && expectedHash != null) throw SandboxError("file_changed", "changed", true)
            val bytes = if (append && old != null) old + content else content
            files[path] = bytes
            return bytes
        }

        override fun delete(path: String) {
            if (files.remove(path) == null) throw SandboxError("file_not_found", "missing", true)
        }

        override fun createDirectory(path: String) {}

        override fun rename(path: String, newName: String): String =
            throw SandboxError("unsupported", "no rename", false)
    }

    private data class IncrementalFixture(
        val root: File,
        val fs: FakeStoreFs,
        val workspace: AppineWorkspace,
        val sys: CountingFdSys,
        val backend: LocalWorkspaceBackend,
    )

    private fun incrementalFixture(domain: String = "app-work", private: Boolean = true): IncrementalFixture {
        val root = Files.createTempDirectory("workspace-incremental").toFile()
        File(root, "a.txt").writeText("one")
        File(root, "b.txt").writeText("two")
        File(root, "same.txt").writeText("same")
        val sys = CountingFdSys(root)
        val gate = WorkspaceFileGate(sys)
        val backend = LocalWorkspaceBackend(domain, root, gate, writable = true, privateSnapshot = private)
        val fs = FakeStoreFs()
        val workspace = AppineWorkspace(domain, backend, Files.createTempDirectory("workspace-incremental-store").toFile(), fs)
        return IncrementalFixture(root, fs, workspace, sys, backend)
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

    private fun interrupted(): Triple<File, File, WorkspaceBackend> {
        val root = Files.createTempDirectory("workspace-journal").toFile()
        val host = File(root, "a").apply { writeText("old") }
        val journal = File(root.parentFile, "journal-" + System.nanoTime())
        val backend = LocalWorkspaceBackend("d", root, CORE_GATE, writable = true)
        val faulty = object : WorkspaceBackend by backend {
            override fun write(rel: String, bytes: ByteArray) {
                if (bytes.decodeToString() == "current") backend.write(rel, bytes)
                throw IOException("lost response and unavailable rollback")
            }
        }
        val fs = FakeStoreFs()
        val workspace = AppineWorkspace("d", faulty, root, fs, journal = journal)
        runBlocking {
            workspace.open()
            workspace.snapshot()
            fs.files["/workspace/a"] = "current".toByteArray()
        }
        assertEquals("workspace_rollback_failed", assertThrows(SandboxError::class.java) {
            runBlocking { workspace.commit() }
        }.code)
        assertTrue(journal.isFile)
        assertEquals("current", host.readText())
        return Triple(host, journal, backend)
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
        val (host, journal, backend) = interrupted()
        val root = host.parentFile
        val workspace = AppineWorkspace("d",FailingBackend(backend,"a"),root,FakeStoreFs(),journal=journal)
        assertThrows(SandboxError::class.java) { runBlocking { workspace.open() } }
        assertEquals("current",host.readText())
        assertTrue(journal.isFile)
        runBlocking { AppineWorkspace("d",backend,root,FakeStoreFs(),journal=journal).open() }
        assertEquals("old",host.readText())
        assertFalse(journal.exists())
    }

    @Test
    fun restoredMtimeDoesNotHideAnEqualLengthEdit(): Unit = runBlocking {
        val f = incrementalFixture()
        f.workspace.open()
        f.workspace.snapshot()
        val path = f.root.resolve("a.txt").toPath()
        val modified = Files.getLastModifiedTime(path)
        val before = f.backend.entryStamp("a.txt")
        Thread.sleep(20)
        Files.write(path, "two".toByteArray())
        Files.setLastModifiedTime(path, modified)
        val after = f.backend.entryStamp("a.txt")
        assertTrue(before == null || before != after)
        f.workspace.snapshot()
        assertEquals("two", f.fs.files.getValue("/workspace/a.txt").decodeToString())
    }

    @Test
    fun changedLinkCountInvalidatesStamp(): Unit = runBlocking {
        val f = incrementalFixture()
        val before = f.backend.entryStamp("a.txt")
        Files.createLink(f.root.resolve("alias").toPath(), f.root.resolve("a.txt").toPath())
        assertNull(f.backend.entryStamp("a.txt"))
        Files.delete(f.root.resolve("alias").toPath())
        assertTrue(before == null || f.backend.entryStamp("a.txt") != null)
    }

    @Test
    fun repeatedSnapshotWithoutHostChangeReadsNothing() = runBlocking {
        val f = incrementalFixture()
        f.workspace.open()
        val first = f.workspace.snapshot()
        assertEquals(setOf("a.txt", "b.txt", "same.txt"), f.sys.reads.toSet())
        assertEquals(setOf("/workspace/a.txt", "/workspace/b.txt", "/workspace/same.txt"), f.fs.files.keys)
        f.sys.reads.clear(); f.fs.reads.clear(); f.fs.writes.clear(); f.fs.batches.clear()
        val second = f.workspace.snapshot()
        assertEquals(first + 1, second)
        assertTrue(f.sys.reads.isEmpty())
        assertTrue(f.fs.reads.isEmpty())
        assertTrue(f.fs.writes.isEmpty())
        assertTrue(f.fs.batches.isEmpty())
        f.workspace.commit()
        assertTrue(f.fs.writes.isEmpty())
        assertEquals("one", File(f.root, "a.txt").readText())
        assertEquals("two", File(f.root, "b.txt").readText())
    }

    @Test
    fun incrementalSnapshotDetectsChangedAddedAndDeletedHostFiles() = runBlocking {
        val f = incrementalFixture()
        f.workspace.open(); f.workspace.snapshot()
        File(f.root, "a.txt").writeText("ONE")
        File(f.root, "new.txt").writeText("new")
        assertTrue(File(f.root, "b.txt").delete())
        // Keep the path occupied by a directory. If the deleted file stayed in the manifest,
        // commit would try to delete this directory and fail instead of succeeding.
        File(f.root, "b.txt").mkdirs()
        f.sys.reads.clear(); f.fs.reads.clear(); f.fs.writes.clear(); f.fs.batches.clear()
        f.workspace.snapshot()
        assertEquals(setOf("a.txt", "new.txt"), f.sys.reads.toSet())
        assertEquals(setOf("/workspace/a.txt", "/workspace/new.txt"), f.fs.writes.toSet())
        assertEquals("ONE", String(f.fs.files.getValue("/workspace/a.txt")))
        assertEquals("new", String(f.fs.files.getValue("/workspace/new.txt")))
        assertFalse(f.fs.files.containsKey("/workspace/b.txt"))
        f.workspace.commit()
        assertTrue(File(f.root, "b.txt").isDirectory)
        assertEquals("ONE", File(f.root, "a.txt").readText())
        assertEquals("new", File(f.root, "new.txt").readText())
    }

    @Test
    fun incrementalSnapshotRereadsFileWhenMetadataChangesWithSameSize() = runBlocking {
        val f = incrementalFixture()
        f.workspace.open(); f.workspace.snapshot()
        val target = File(f.root, "a.txt")
        target.writeText("two") // same length as "one"; the metadata stamp must change
        target.setLastModified(target.lastModified() + 5_000)
        f.sys.reads.clear(); f.fs.reads.clear(); f.fs.writes.clear()
        f.workspace.snapshot()
        assertEquals(setOf("a.txt"), f.sys.reads.toSet())
        assertEquals(setOf("/workspace/a.txt"), f.fs.writes.toSet())
        assertEquals("two", String(f.fs.files.getValue("/workspace/a.txt")))
    }

    @Test
    fun incrementalNoChangeSnapshotStillDetectsHostConflictOnCommit() = runBlocking {
        val f = incrementalFixture()
        f.workspace.open(); f.workspace.snapshot(); f.workspace.snapshot()
        File(f.root, "a.txt").writeText("host-change")
        f.fs.files["/workspace/new.txt"] = "guest".toByteArray()
        val error = assertThrows(SandboxError::class.java) { runBlocking { f.workspace.commit() } }
        assertEquals("workspace_conflict", error.code)
        assertEquals("host-change", File(f.root, "a.txt").readText())
        assertFalse(File(f.root, "new.txt").exists())
    }

    @Test
    fun commitRefreshesStampsSoNextSnapshotSkipsWrittenFiles() = runBlocking {
        val f = incrementalFixture()
        f.workspace.open(); f.workspace.snapshot()
        f.fs.files["/workspace/a.txt"] = "ONE".toByteArray()
        f.fs.files["/workspace/new.txt"] = "new".toByteArray()
        f.workspace.commit()
        assertEquals("ONE", File(f.root, "a.txt").readText())
        assertEquals("new", File(f.root, "new.txt").readText())
        f.sys.reads.clear(); f.fs.reads.clear(); f.fs.writes.clear(); f.fs.batches.clear()
        f.workspace.snapshot()
        assertTrue(f.sys.reads.isEmpty())
        assertTrue(f.fs.writes.isEmpty())
        assertEquals("ONE", String(f.fs.files.getValue("/workspace/a.txt")))
        assertEquals("new", String(f.fs.files.getValue("/workspace/new.txt")))
    }

    @Test
    fun failedSnapshotInvalidatesIncrementalStateAndNextSnapshotReadsAll() = runBlocking {
        val f = incrementalFixture()
        f.workspace.open(); f.workspace.snapshot()
        File(f.root, "a.txt").writeText("A2")
        f.fs.failBatch = f.fs.batches.size + 1
        val error = assertThrows(SandboxError::class.java) { runBlocking { f.workspace.snapshot() } }
        assertEquals("workspace_write_failed", error.code)
        assertEquals("workspace_conflict", assertThrows(SandboxError::class.java) {
            runBlocking { f.workspace.commit() }
        }.code)
        f.fs.failBatch = 0
        f.sys.reads.clear(); f.fs.writes.clear()
        f.workspace.snapshot()
        assertEquals(setOf("a.txt", "b.txt", "same.txt"), f.sys.reads.toSet())
        assertEquals("A2", String(f.fs.files.getValue("/workspace/a.txt")))
        f.workspace.commit()
        assertEquals("A2", File(f.root, "a.txt").readText())
    }

    @Test
    fun failedCommitRollbackInvalidatesFastPathAndNextSnapshotRepairsStore() = runBlocking {
        val root = Files.createTempDirectory("workspace-rollback-inc").toFile()
        File(root, "a.txt").writeText("A")
        File(root, "b.txt").writeText("B")
        val sys = CountingFdSys(root)
        val gate = WorkspaceFileGate(sys)
        val delegate = LocalWorkspaceBackend("domain-bi", root, gate, writable = true)
        val fs = FakeStoreFs()
        val journal = File(root.parentFile, "rollback-inc-${System.nanoTime()}.json")
        val workspace = AppineWorkspace(
            "domain-bi", FailingBackend(delegate, "b.txt"),
            Files.createTempDirectory("workspace-rollback-inc-store").toFile(), fs, journal = journal,
        )
        workspace.open(); workspace.snapshot()
        fs.files["/workspace/a.txt"] = "A2".toByteArray()
        fs.files["/workspace/b.txt"] = "B2".toByteArray()
        assertEquals("workspace_write_failed", assertThrows(SandboxError::class.java) {
            runBlocking { workspace.commit() }
        }.code)
        assertEquals("A", File(root, "a.txt").readText())
        assertEquals("B", File(root, "b.txt").readText())
        assertFalse(journal.exists())
        sys.reads.clear(); fs.reads.clear(); fs.writes.clear(); fs.batches.clear()
        workspace.snapshot()
        assertEquals(setOf("a.txt", "b.txt"), sys.reads.toSet())
        assertEquals("A", String(fs.files.getValue("/workspace/a.txt")))
        assertEquals("B", String(fs.files.getValue("/workspace/b.txt")))
        workspace.commit()
        assertEquals("A", File(root, "a.txt").readText())
        assertEquals("B", File(root, "b.txt").readText())
    }

    @Test
    fun revokedAuthorizationInvalidatesIncrementalFastPath() = runBlocking {
        val root = Files.createTempDirectory("workspace-revoke-inc").toFile()
        File(root, "a.txt").writeText("one")
        var valid = true
        val sys = CountingFdSys(root)
        val gate = WorkspaceFileGate(sys)
        val backend = LocalWorkspaceBackend("domain-ri", root, gate, writable = true, privateSnapshot = true) { valid }
        val fs = FakeStoreFs()
        val workspace = AppineWorkspace("domain-ri", backend, Files.createTempDirectory("store").toFile(), fs)
        workspace.open(); workspace.snapshot()
        val version = workspace.currentVersion
        valid = false
        assertEquals("workspace_revoked", assertThrows(SandboxError::class.java) {
            runBlocking { workspace.snapshot() }
        }.code)
        assertEquals(version, workspace.currentVersion)
        valid = true
        fs.files["/workspace/a.txt"] = "drift".toByteArray()
        sys.reads.clear(); fs.writes.clear()
        workspace.snapshot()
        assertTrue("a.txt" in sys.reads)
        assertEquals("one", String(fs.files.getValue("/workspace/a.txt")))
        workspace.revoke()
        assertEquals("workspace_revoked", assertThrows(SandboxError::class.java) {
            runBlocking { workspace.snapshot() }
        }.code)
    }

    @Test
    fun backendWithoutStampsAlwaysReadsAllFiles() = runBlocking {
        val root = Files.createTempDirectory("workspace-nostamp").toFile()
        File(root, "a.txt").writeText("one")
        File(root, "b.txt").writeText("two")
        val sys = CountingFdSys(root)
        val gate = WorkspaceFileGate(sys)
        val delegate = LocalWorkspaceBackend("domain-s", root, gate, writable = true)
        val backend = NoStampBackend(delegate)
        val fs = FakeStoreFs()
        val workspace = AppineWorkspace("domain-s", backend, Files.createTempDirectory("store").toFile(), fs)
        workspace.open(); workspace.snapshot()
        assertEquals(setOf("a.txt", "b.txt"), backend.reads.toSet())
        backend.reads.clear(); sys.reads.clear(); fs.writes.clear()
        workspace.snapshot()
        assertEquals(setOf("a.txt", "b.txt"), backend.reads.toSet())
        assertEquals(setOf("a.txt", "b.txt"), sys.reads.toSet())
        assertEquals(setOf("/workspace/a.txt", "/workspace/b.txt"), fs.writes.toSet())
    }

    @Test
    fun safBackendWithoutStampsUsesFullSnapshotPath() = runBlocking {
        val folders = MemoryFolders()
        val backend = SafWorkspaceBackend("saf-inc", folders, "/r", writable = true)
        val fs = FakeStoreFs()
        val workspace = AppineWorkspace(
            "saf-inc", backend, Files.createTempDirectory("saf-inc-store").toFile(), fs,
        )
        workspace.open(); workspace.snapshot()
        assertEquals(setOf("/workspace/a.txt", "/workspace/b.txt"), fs.files.keys)
        val readsAfterFirst = folders.readCount
        fs.writes.clear()
        workspace.snapshot()
        assertEquals(readsAfterFirst + 2, folders.readCount)
        assertEquals(setOf("/workspace/a.txt", "/workspace/b.txt"), fs.writes.toSet())
    }

    @Test fun concurrentSessionsShareOneSnapshotAndOnlyTheLastCloseWritesBack() = runBlocking {
        val (root, fs, workspace) = fixture()
        workspace.open()
        workspace.beginSession()
        fs.files["/workspace/a.txt"] = "first".toByteArray()
        workspace.beginSession()
        assertEquals("first", fs.files.getValue("/workspace/a.txt").decodeToString())
        assertEquals("sessions_active", assertThrows(SandboxError::class.java) {
            runBlocking { workspace.commit() }
        }.code)
        workspace.endSession()
        assertEquals("one", File(root, "a.txt").readText())
        workspace.endSession(writeBack = false)
        assertEquals("first", File(root, "a.txt").readText())
        val after = workspace.currentVersion
        workspace.endSession()
        assertEquals(after, workspace.currentVersion)
    }

    @Test fun aFailedLaunchReleasesTheSessionWithoutPublishingChanges() = runBlocking {
        val (root, fs, workspace) = fixture()
        workspace.open()
        workspace.beginSession()
        fs.files["/workspace/a.txt"] = "partial".toByteArray()
        workspace.endSession(writeBack = false)
        workspace.beginSession()
        assertEquals("one", fs.files.getValue("/workspace/a.txt").decodeToString())
        workspace.endSession()
        assertEquals("one", File(root, "a.txt").readText())
    }

    @Test fun interruptedSnapshotDoesNotResurrectAHostDeletionOrLoseAnOversizeConflict(): Unit = runBlocking {
        val root = Files.createTempDirectory("private-recovery").toFile()
        try {
            val host = File(root, "work").apply { mkdirs() }
            val removed = File(host, "removed").apply { writeText("one") }
            val kept = File(host, "kept").apply { writeText("two") }
            val backend = LocalWorkspaceBackend("work", host, CORE_GATE, writable = true, privateSnapshot = true)
            val fs = FakeStoreFs()
            fun workspace() = AppineWorkspace("work", backend, root, fs, journal = File(root, "journal"),
                maxBytes = 10, onPrivateOverflow = {})
            workspace().apply { open(); beginSession() }
            assertTrue(removed.delete())
            kept.writeText("now too big to fit")
            fs.files["/workspace/kept"] = "edited".toByteArray()
            val blocked = assertThrows(SandboxError::class.java) {
                runBlocking { workspace().apply { open(); beginSession() } }
            }
            assertEquals("workspace_conflict", blocked.code)
            assertTrue(File(root, "journal.active").isFile)
            assertEquals("edited", fs.files.getValue("/workspace/kept").decodeToString())
            kept.writeText("two")
            workspace().apply { open(); beginSession(); endSession() }
            assertFalse(removed.exists())
            assertFalse("/workspace/removed" in fs.files)
            assertEquals("edited", kept.readText())
        } finally { root.deleteRecursively() }
    }

    @Test fun aHostDeletionMustNotEraseAnUncommittedGuestEdit(): Unit = runBlocking {
        val (root, fs, workspace) = fixture()
        workspace.open()
        workspace.snapshot()
        File(root, "a.txt").delete()
        fs.files["/workspace/a.txt"] = "different".toByteArray()
        assertEquals("workspace_conflict", assertThrows(SandboxError::class.java) {
            runBlocking { workspace.snapshot() }
        }.code)
        assertEquals("different", fs.files.getValue("/workspace/a.txt").decodeToString())
        assertFalse(File(root, "a.txt").exists())
        assertThrows(SandboxError::class.java) { runBlocking { workspace.commit() } }
    }

    @Test fun aProviderThatFailsAfterWritingIsRolledBack() = runBlocking {
        val root = Files.createTempDirectory("ws-uncertain").toFile()
        File(root, "a").writeText("before")
        val host = LocalWorkspaceBackend("d", root, CORE_GATE, writable = true)
        val uncertain = object : WorkspaceBackend by host {
            override fun write(rel: String, bytes: ByteArray) {
                host.write(rel, bytes)
                if (bytes.decodeToString() == "after") throw IOException("lost response")
            }
        }
        val fs = FakeStoreFs()
        val workspace = AppineWorkspace("d", uncertain, root, fs)
        workspace.open()
        workspace.snapshot()
        fs.files["/workspace/a"] = "after".toByteArray()
        assertThrows(IOException::class.java) { runBlocking { workspace.commit() } }
        assertEquals("before", File(root, "a").readText())
    }

    @Test fun recoveryRefusesToOverwriteNewerHostData() {
        val (host, journal, backend) = interrupted()
        val root = host.parentFile
        host.writeText("later")
        val workspace = AppineWorkspace("d", backend, root, FakeStoreFs(), journal = journal)
        assertThrows(IOException::class.java) { runBlocking { workspace.open() } }
        assertTrue(journal.isFile)
        assertEquals("later", File(root, "a").readText())
    }

    @Test fun nativeCleanupOnlyDropsUnchangedPrivateCopies() {
        val root = Files.createTempDirectory("workspace-retire").toFile()
        val original = "previous".toByteArray()
        val digest = WorkspacePaths.sha256(original)
        fun cleanup(): Int {
            val process = ProcessBuilder("python3", "-I", "-S", "-c", NativeWorkspaceStoreFs.DISCARD,
                root.path, "folder/file", digest).redirectErrorStream(true).start()
            process.inputStream.use { it.readBytes() }
            return process.waitFor()
        }
        val folder = File(root, "folder").apply { mkdir() }
        val file = File(folder, "file").apply { writeText("edit") }
        try {
            assertTrue(cleanup() != 0)
            assertEquals("edit", file.readText())
            file.writeBytes(original)
            val link = Files.createLink(root.resolve("alias").toPath(), file.toPath())
            assertTrue(cleanup() != 0)
            Files.delete(link)
            assertEquals(0, cleanup())
            assertFalse(file.exists())
            assertEquals(0, cleanup())
            folder.delete()
            File(root, "file").writeBytes(original)
            Files.createSymbolicLink(folder.toPath(), root.toPath())
            assertTrue(cleanup() != 0)
            assertTrue(File(root, "file").isFile)
        } finally {
            if (Files.isSymbolicLink(folder.toPath())) Files.delete(folder.toPath())
            root.deleteRecursively()
        }
    }


    @Test fun openingAnotherPrivateWorkspaceDoesNotInvalidatePendingEdits() = runBlocking {
        val f = incrementalFixture()
        f.workspace.open()
        f.workspace.beginSession()
        f.fs.files["/workspace/a.txt"] = "edit".toByteArray()
        assertTrue(File(f.root, "new-session/tmp").mkdirs())
        f.workspace.beginSession()
        f.workspace.endSession()
        f.workspace.endSession()
        assertEquals("edit", File(f.root, "a.txt").readText())
        assertTrue(File(f.root, "new-session/tmp").isDirectory)
    }

    @Test fun aNewHardLinkRetiresThePreviousRegularGuestCopy() = runBlocking {
        val f = incrementalFixture()
        f.workspace.open()
        f.workspace.snapshot()
        Files.createLink(f.root.toPath().resolve("linked"), f.root.toPath().resolve("a.txt"))
        f.workspace.snapshot()
        assertFalse("/workspace/a.txt" in f.fs.files)
        assertFalse("/workspace/linked" in f.fs.files)
        assertEquals("one", File(f.root, "a.txt").readText())
    }

    @Test fun duplicateHostEntriesAreRejectedEvenOnCacheHits() = runBlocking {
        val f = incrementalFixture(private = false)
        var duplicate = false
        val host = object : WorkspaceBackend by f.backend {
            override fun list() = f.backend.list().let { if (duplicate) it + it.first() else it }
        }
        val workspace = AppineWorkspace(host.domain, host, f.root, f.fs)
        workspace.open()
        workspace.snapshot()
        duplicate = true
        assertEquals("workspace_conflict", assertThrows(SandboxError::class.java) {
            runBlocking { workspace.snapshot() }
        }.code)
    }

    @Test fun unconfirmedHostWriteCannotBecomeAnIncrementalBaseline() = runBlocking {
        val f = incrementalFixture(private = false)
        val host = object : WorkspaceBackend by f.backend {
            override fun write(rel: String, bytes: ByteArray) = Unit
        }
        val workspace = AppineWorkspace(host.domain, host, f.root, f.fs)
        workspace.open()
        workspace.snapshot()
        f.fs.files["/workspace/a.txt"] = "edit".toByteArray()
        assertEquals("workspace_write_failed", assertThrows(SandboxError::class.java) {
            runBlocking { workspace.commit() }
        }.code)
        assertEquals("one", File(f.root, "a.txt").readText())
    }

    @Test fun aHostEditDuringGuestImportRejectsTheSnapshot() = runBlocking {
        val f = incrementalFixture(private = false)
        val store = object : WorkspaceStoreFs by f.fs {
            override suspend fun write(store: File, path: String, bytes: ByteArray, mode: Int) {
                f.fs.write(store, path, bytes, mode)
                File(f.root, "a.txt").writeText("modified during import")
            }
        }
        val workspace = AppineWorkspace(f.backend.domain, f.backend, f.root, store)
        workspace.open()
        assertEquals("workspace_conflict", assertThrows(SandboxError::class.java) {
            runBlocking { workspace.beginSession() }
        }.code)
        assertEquals("modified during import", File(f.root, "a.txt").readText())
    }
}
