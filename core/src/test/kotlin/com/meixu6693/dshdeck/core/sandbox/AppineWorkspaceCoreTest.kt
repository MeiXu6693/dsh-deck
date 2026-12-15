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
    private val CORE_GATE = WorkspaceFileGate(NioFdSys)
    private class FakeStoreFs : WorkspaceStoreFs {
        val files = TreeMap<String, ByteArray>()
        var links: List<String> = emptyList()
        var failReads: Set<String> = emptySet()
        var listSupported = true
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
            val backend = LocalWorkspaceBackend(domain, root, CORE_GATE, writable = true, omitPrivateSymlinks = true)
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
        val backend = LocalWorkspaceBackend("app-work", root, CORE_GATE, writable = true, omitPrivateSymlinks = true)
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
    fun privateSnapshotStillRejectsSymlinkRoot() {
        val root = Files.createTempDirectory("base")
        val link = Files.createSymbolicLink(root.resolve("root"), Files.createTempDirectory("elsewhere"))
        val backend = LocalWorkspaceBackend("app-work", link.toFile(), CORE_GATE, writable = true, omitPrivateSymlinks = true)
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
