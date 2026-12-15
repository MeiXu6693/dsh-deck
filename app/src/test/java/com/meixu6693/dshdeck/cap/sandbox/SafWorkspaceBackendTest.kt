package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.core.sandbox.*
import com.meixu6693.dshdeck.core.cap.sandbox.FolderEntry
import com.meixu6693.dshdeck.core.cap.sandbox.FolderFiles
import com.meixu6693.dshdeck.core.cap.sandbox.FolderPage
import com.meixu6693.dshdeck.core.workspace.SandboxError
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/** SAF-backed authorization uses the FolderFiles port and never invents success on unsupported providers. */
class SafWorkspaceBackendTest {
    private class FakeFolders : FolderFiles {
        val files = mutableMapOf("/folders/r/a.txt" to "one".toByteArray(), "/folders/r/sub/b.txt" to "two".toByteArray())
        val dirs = setOf("/folders/r/sub")
        var unsupportedDelete = false
        var failRead = false

        override fun list(path: String?): FolderPage {
            if (path == null || path == "/folders") return FolderPage(listOf(FolderEntry("/folders/r", "r", true, true)))
            val prefix = path.trimEnd('/') + "/"
            val entries = buildList {
                for (d in dirs.filter { it.startsWith(prefix) && it.removePrefix(prefix).let { p -> '/' !in p } }) {
                    add(FolderEntry(d, d.substringAfterLast('/'), true, true))
                }
                for ((p, b) in files) {
                    if (!p.startsWith(prefix)) continue
                    val rest = p.removePrefix(prefix)
                    if ('/' in rest) continue
                    add(FolderEntry(p, rest, false, true, b.size.toLong()))
                }
            }
            if (entries.isEmpty() && path != "/folders/r") return FolderPage(emptyList())
            return FolderPage(entries)
        }

        override fun read(path: String): ByteArray {
            if (failRead) throw SandboxError("folder_io", "read failure", true)
            return files[path] ?: throw SandboxError("file_not_found", "missing", true)
        }

        override fun write(path: String, content: ByteArray, expectedHash: String?, append: Boolean): ByteArray {
            val old = files[path]
            if (old != null && expectedHash == null) throw SandboxError("file_changed", "changed", true)
            if (old != null && expectedHash != null && FolderFiles.hash(old) != expectedHash) throw SandboxError("file_changed", "changed", true)
            if (old == null && expectedHash != null) throw SandboxError("file_changed", "changed", true)
            val bytes = if (append && old != null) old + content else content
            files[path] = bytes
            return bytes
        }

        override fun delete(path: String) {
            if (unsupportedDelete) throw SandboxError("unsupported", "no delete", false)
            if (files.remove(path) == null) throw SandboxError("file_not_found", "missing", true)
        }

        override fun createDirectory(path: String) {
            if (files.containsKey(path)) throw SandboxError("file_exists", "exists", true)
            dirs.plus(path)
        }

        override fun rename(path: String, newName: String): String {
            val bytes = files.remove(path) ?: throw SandboxError("file_not_found", "missing", true)
            val newPath = path.substringBeforeLast('/') + "/" + newName
            files[newPath] = bytes
            return newPath
        }
    }

    @Test
    fun listsReadsAndWritesRelativePathsThroughSaf() = runBlocking {
        val folders = FakeFolders()
        val backend = SafWorkspaceBackend("saf-1", folders, "/folders/r", writable = true)
        assertEquals(listOf("a.txt", "sub", "sub/b.txt"), backend.list().map { it.path })
        assertEquals("one", String(backend.read("a.txt")!!))
        assertNull(backend.read("missing.txt"))
        backend.write("a.txt", "ONE".toByteArray())
        assertEquals("ONE", String(folders.files.getValue("/folders/r/a.txt")))
        backend.write("new.txt", "new".toByteArray())
        assertEquals("new", String(folders.files.getValue("/folders/r/new.txt")))
        assertThrows(SandboxError::class.java) {
            // simulate a concurrent host modification between read and write
            folders.files["/folders/r/a.txt"] = "host".toByteArray()
            backend.write("a.txt", "guest".toByteArray())
        }
        backend.delete("new.txt")
        assertNull(folders.files["/folders/r/new.txt"])
    }

    @Test
    fun revokedAndUnsupportedProviderAreExplicit() = runBlocking {
        val folders = FakeFolders()
        var valid = true
        val backend = SafWorkspaceBackend("saf-2", folders, "/folders/r", writable = true) { valid }
        valid = false
        val revoked = assertThrows(SandboxError::class.java) { backend.list() }
        assertEquals("workspace_revoked", revoked.code)
        valid = true
        folders.unsupportedDelete = true
        val unsupported = assertThrows(SandboxError::class.java) { backend.delete("a.txt") }
        assertEquals("provider_unsupported", unsupported.code)
        folders.failRead = true
        val read = assertThrows(SandboxError::class.java) { backend.read("a.txt") }
        assertEquals("folder_io", read.code)
    }
}
