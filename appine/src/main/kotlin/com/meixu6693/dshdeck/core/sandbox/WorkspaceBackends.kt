package com.meixu6693.dshdeck.core.sandbox

import com.meixu6693.dshdeck.core.cap.sandbox.FolderFiles
import com.meixu6693.dshdeck.core.workspace.SandboxError
import com.meixu6693.dshdeck.core.workspace.WorkspaceFileGate
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal const val EXECUTE_BITS = 0b001001001

/** Permissions come from the same verified handle as the bytes. Never import set-id or write bits. */
class WorkspaceData(val bytes: ByteArray, val executeBits: Int = 0) {
    init { require(executeBits and EXECUTE_BITS == executeBits) }
    internal fun snapshot() = WorkspaceSnapshotFile(bytes.size.toLong(), WorkspacePaths.sha256(bytes), executeBits)
}

/**
 * [stamp] is a cheap metadata token for a regular file (size, timestamps, link count and
 * file key). Equal stamps let a snapshot skip reading unchanged host content; null means
 * the backend cannot prove a file is unchanged and callers must read it.
 */
data class WorkspaceEntry(
    val path: String,
    val directory: Boolean,
    val size: Long,
    val stamp: String? = null,
    // Keep the ordinary conflict check even when a filesystem cannot prove cacheability.
    val versionStamp: String? = stamp,
)

/** Host-side authorized directory exposed as relative paths; never sees Appine store paths. */
interface WorkspaceBackend {
    val domain: String
    val writable: Boolean
    fun authorized(): Boolean
    fun list(): List<WorkspaceEntry>
    /** Null strictly means the file does not exist; any other failure throws IOException. */
    fun read(rel: String): ByteArray?
    fun write(rel: String, bytes: ByteArray)
    fun delete(rel: String)
    fun mkdir(rel: String)
    fun version(): String
    /** Metadata token for [rel] after a write/delete, or null when the backend cannot provide one. */
    fun entryStamp(rel: String): String? = null
}

/** Validates the relative path before it is ever joined with a host or store path. */
object WorkspacePaths {
    fun normalize(rel: String): String {
        if (rel.isEmpty() || rel.length > 4096 || rel.startsWith('/') || rel.contains('\\') ||
            rel.any { it.code < 32 || it.code == 127 || it == '\u0000' }
        ) throw SandboxError("invalid_path", "The relative path is not allowed.", recoverable = true)
        val parts = rel.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." || it.length > 255 }) {
            throw SandboxError("invalid_path", "The relative path is not allowed.", recoverable = true)
        }
        return parts.joinToString("/")
    }

    fun join(root: String, rel: String): String = root.trimEnd('/') + "/" + normalize(rel)

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).let { digest ->
            val hex = "0123456789abcdef"
            buildString(64) {
                for (byte in digest) {
                    append(hex[(byte.toInt() and 255) ushr 4])
                    append(hex[byte.toInt() and 15])
                }
            }
        }

    fun sha256File(file: File): String = MessageDigest.getInstance("SHA-256").let { md ->
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                md.update(buffer, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }
}

/** Authorized Android directory guarded by the existing handle-verifying file gate. */
class LocalWorkspaceBackend(
    override val domain: String,
    private val root: File,
    private val gate: WorkspaceFileGate,
    override val writable: Boolean,
    // Only Deck-owned trees opt into migration rules. External grants stay strict.
    internal val privateSnapshot: Boolean = false,
    private val authorization: () -> Boolean = { root.isDirectory },
) : WorkspaceBackend {
    override fun authorized(): Boolean = authorization()

    internal val fileLimit get() = if (privateSnapshot) PRIVATE_MAX_FILES else MAX_FILES

    // Only known package caches directly under the private root. Keep projects, profile
    // dependencies, configs and attachments. Never export guest caches over host caches.
    internal fun isCache(rel: String): Boolean = privateSnapshot &&
        CACHE_ROOTS.any { rel == it || rel.startsWith("$it/") }

    override fun list(): List<WorkspaceEntry> = withContextLike {
        if (!authorized()) throw SandboxError("workspace_revoked", "The folder authorization is no longer valid.", true)
        val base = root.toPath()
        if (Files.isSymbolicLink(base)) {
            throw SandboxError("link_not_allowed", "The workspace root cannot be a symbolic link.", true)
        }
        if (!Files.isDirectory(base, LinkOption.NOFOLLOW_LINKS)) return@withContextLike emptyList()
        val out = mutableListOf<WorkspaceEntry>()
        var count = 0
        Files.walkFileTree(base, object : java.nio.file.SimpleFileVisitor<java.nio.file.Path>() {
            override fun preVisitDirectory(dir: java.nio.file.Path, attrs: BasicFileAttributes): java.nio.file.FileVisitResult {
                if (dir != base) {
                    val rel = WorkspacePaths.normalize(base.relativize(dir).joinToString("/") { it.fileName.toString() })
                    if (isCache(rel)) return java.nio.file.FileVisitResult.SKIP_SUBTREE
                    out += WorkspaceEntry(rel, directory = true, size = 0)
                }
                return java.nio.file.FileVisitResult.CONTINUE
            }

            override fun visitFile(file: java.nio.file.Path, attrs: BasicFileAttributes): java.nio.file.FileVisitResult {
                if (attrs.isSymbolicLink) {
                    // walkFileTree does not follow links. Never import the link or its target.
                    if (privateSnapshot) return java.nio.file.FileVisitResult.CONTINUE
                    throw SandboxError("link_not_allowed", "Symbolic links are not allowed in an authorized folder.", true)
                }
                if (!attrs.isRegularFile) {
                    if (privateSnapshot) return java.nio.file.FileVisitResult.CONTINUE
                    throw SandboxError("not_a_file", "Only regular files are allowed in an authorized folder.", true)
                }
                val rel = WorkspacePaths.normalize(base.relativize(file).joinToString("/") { it.fileName.toString() })
                if (isCache(rel)) return java.nio.file.FileVisitResult.CONTINUE
                if (++count > fileLimit) throw SandboxError("quota_exceeded", "Too many files in the authorized folder.", false)
                val stamp = stampOf(file, attrs)
                out += WorkspaceEntry(rel, false, attrs.size(), stamp, stamp ?: basicStamp(attrs))
                return java.nio.file.FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: java.nio.file.Path, exc: IOException): java.nio.file.FileVisitResult {
                throw SandboxError("workspace_read_failed", "The authorized folder could not be read.", true)
            }
        })
        out.sortedBy { it.path }
    }

    override fun read(rel: String): ByteArray? = readData(rel)?.bytes

    internal fun readData(rel: String): WorkspaceData? {
        val path = WorkspacePaths.normalize(rel)
        if (!authorized()) throw SandboxError("workspace_revoked", "The folder authorization is no longer valid.", true)
        return try {
            gate.openRead(root, path).use { g ->
                if (g.size > MAX_FILE_BYTES) throw SandboxError("file_too_large", "A file exceeds the snapshot limit.", false)
                val bytes = g.read(0, g.size.toInt())
                if (bytes.size.toLong() != g.size || g.currentSize() != g.size) throw IOException("Incomplete workspace read")
                WorkspaceData(bytes, g.stat.mode and EXECUTE_BITS)
            }
        } catch (e: SandboxError) {
            if (e.code == WorkspaceFileGate.FILE_NOT_FOUND) null else throw e
        } catch (e: IOException) {
            throw SandboxError("workspace_read_failed", "The file could not be read; the original is kept.", true)
        }
    }

    override fun write(rel: String, bytes: ByteArray) = writeData(rel, WorkspaceData(bytes))

    internal fun writeData(rel: String, data: WorkspaceData) {
        val path = WorkspacePaths.normalize(rel)
        if (!writable) throw SandboxError("read_only", "This authorization is read-only.", true)
        if (!authorized()) throw SandboxError("workspace_revoked", "The folder authorization is no longer valid.", true)
        if (data.bytes.size > MAX_FILE_BYTES) throw SandboxError("file_too_large", "A file exceeds the snapshot limit.", false)
        try {
            gate.replace(root, path, data.bytes, mode = 420 or data.executeBits, preserveLinks = privateSnapshot)
        } catch (e: SandboxError) {
            throw e
        } catch (e: IOException) {
            throw SandboxError("workspace_write_failed", "The file could not be written.", true)
        }
    }

    override fun delete(rel: String) {
        val path = WorkspacePaths.normalize(rel)
        if (!writable) throw SandboxError("read_only", "This authorization is read-only.", true)
        if (!authorized()) throw SandboxError("workspace_revoked", "The folder authorization is no longer valid.", true)
        try {
            gate.delete(root, path)
        } catch (e: SandboxError) {
            if (e.code == WorkspaceFileGate.FILE_NOT_FOUND) return
            if (e.code == WorkspaceFileGate.NOT_A_FILE) {
                // The host replaced the file with a directory/link after the snapshot. Ambiguous:
                // keep it and fail the commit instead of deleting something we did not review.
                throw SandboxError("workspace_conflict", "The host entry changed type; the original is kept.", true)
            }
            throw e
        }
    }

    override fun mkdir(rel: String) {
        val path = WorkspacePaths.normalize(rel)
        if (!writable) return
        if (!authorized()) throw SandboxError("workspace_revoked", "The folder authorization is no longer valid.", true)
        gate.mkdirs(root, path)
    }

    override fun version(): String = versionOf(list())

    internal fun versionOf(entries: List<WorkspaceEntry>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for (entry in entries) {
            // Private workspaces import files only. A second console may create its
            // empty working directory while another console holds the snapshot.
            if (privateSnapshot && entry.directory) continue
            digest.update(entry.path.toByteArray(Charsets.UTF_8))
            digest.update(0)
            if (!entry.directory) {
                digest.update(entry.size.toString().toByteArray())
                digest.update((entry.versionStamp ?: "").toByteArray(Charsets.UTF_8))
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    override fun entryStamp(rel: String): String? {
        val path = WorkspacePaths.normalize(rel)
        if (!authorized()) return null
        return try {
            val target = java.nio.file.Paths.get(root.absolutePath, *path.split('/').toTypedArray())
            val attrs = Files.readAttributes(target, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            if (!attrs.isRegularFile) null else stampOf(target, attrs)
        } catch (e: IOException) {
            null
        } catch (e: SecurityException) {
            null
        }
    }

    private fun basicStamp(attrs: BasicFileAttributes): String =
        "${attrs.size()}|${attrs.lastModifiedTime().to(TimeUnit.NANOSECONDS)}|${attrs.fileKey() ?: ""}"

    /** Unix attribute lists have a single view prefix. Without ctime or a single link,
     * use the regular gated read path on every snapshot. */
    private fun stampOf(path: java.nio.file.Path, attrs: BasicFileAttributes): String? {
        if (attrs.fileKey() == null) return null
        val unix = try {
            Files.readAttributes(path, "unix:ctime,nlink", LinkOption.NOFOLLOW_LINKS)
        } catch (_: UnsupportedOperationException) {
            return null
        } catch (_: IllegalArgumentException) {
            return null
        } catch (_: IOException) {
            return null
        } catch (_: SecurityException) {
            return null
        }
        val changed = unix["ctime"] as? java.nio.file.attribute.FileTime ?: return null
        if ((unix["nlink"] as? Number)?.toLong() != 1L) return null
        return "${basicStamp(attrs)}|${changed.to(TimeUnit.NANOSECONDS)}"
    }

    private fun <T> withContextLike(block: () -> T): T = try {
        block()
    } catch (e: SandboxError) {
        throw e
    } catch (e: IOException) {
        throw SandboxError("workspace_read_failed", "The authorized folder could not be read.", true)
    } catch (e: java.io.UncheckedIOException) {
        throw SandboxError("workspace_read_failed", "The authorized folder could not be read.", true)
    }

    companion object {
        private val CACHE_ROOTS = listOf(".pnpm-store", ".local/share/pnpm/store", ".cache/pnpm", ".npm/_cacache", ".npm/_npx")
        private const val PRIVATE_MAX_FILES = 65_536
        const val MAX_FILES = 4096
        const val MAX_FILE_BYTES = 64L shl 20
    }
}

/** SAF-backed authorization using the existing FolderFiles port (list/read/write/delete/rename). */
class SafWorkspaceBackend(
    override val domain: String,
    private val folders: FolderFiles,
    private val rootPath: String,
    override val writable: Boolean,
    private val authorization: () -> Boolean = { true },
) : WorkspaceBackend {
    private val remembered = HashMap<String, String?>()

    override fun authorized(): Boolean = authorization()

    private fun path(rel: String) = rootPath.trimEnd('/') + "/" + WorkspacePaths.normalize(rel)

    private fun relOf(full: String): String? {
        val prefix = rootPath.trimEnd('/') + "/"
        if (!full.startsWith(prefix)) return null
        return runCatching { WorkspacePaths.normalize(full.removePrefix(prefix)) }.getOrNull()
    }

    override fun list(): List<WorkspaceEntry> {
        if (!authorized()) throw SandboxError("workspace_revoked", "The folder authorization is no longer valid.", true)
        val out = mutableListOf<WorkspaceEntry>()
        val pending = ArrayDeque<String>()
        pending.add(rootPath)
        var visited = 0
        while (pending.isNotEmpty()) {
            val current = pending.removeFirst()
            val page = try {
                folders.list(current)
            } catch (e: SandboxError) {
                if (current == rootPath && e.code == "file_not_found") return emptyList()
                throw e
            }
            if (page.truncated) throw SandboxError("workspace_read_failed", "The provider truncated the folder listing.", true)
            for (entry in page.entries) {
                if (++visited > LocalWorkspaceBackend.MAX_FILES) {
                    throw SandboxError("quota_exceeded", "Too many entries in the authorized folder.", false)
                }
                val rel = relOf(entry.path) ?: continue
                out += WorkspaceEntry(rel, entry.directory, entry.size ?: 0L)
                if (entry.directory) pending.addLast(entry.path)
            }
        }
        return out.sortedBy { it.path }
    }

    override fun read(rel: String): ByteArray? {
        if (!authorized()) throw SandboxError("workspace_revoked", "The folder authorization is no longer valid.", true)
        val target = path(rel)
        return try {
            val bytes = folders.read(target)
            synchronized(remembered) { remembered[WorkspacePaths.normalize(rel)] = FolderFiles.hash(bytes) }
            bytes
        } catch (e: SandboxError) {
            if (e.code == "file_not_found") {
                synchronized(remembered) { remembered[WorkspacePaths.normalize(rel)] = null }
                null
            } else throw e
        } catch (e: IOException) {
            throw SandboxError("workspace_read_failed", "The folder file could not be read; the original is kept.", true)
        } catch (e: SecurityException) {
            throw SandboxError("folder_access_denied", "The folder permission was removed.", true)
        }
    }

    override fun write(rel: String, bytes: ByteArray) {
        if (!writable) throw SandboxError("read_only", "This authorization is read-only.", true)
        if (!authorized()) throw SandboxError("workspace_revoked", "The folder authorization is no longer valid.", true)
        if (bytes.size > LocalWorkspaceBackend.MAX_FILE_BYTES) {
            throw SandboxError("file_too_large", "A file exceeds the snapshot limit.", false)
        }
        val target = path(rel)
        val key = WorkspacePaths.normalize(rel)
        val oldHash = synchronized(remembered) {
            if (remembered.containsKey(key)) remembered[key] else read(rel)?.let { FolderFiles.hash(it) }
        }
        try {
            folders.write(target, bytes, oldHash, append = false)
            synchronized(remembered) { remembered[key] = FolderFiles.hash(bytes) }
        } catch (e: SandboxError) {
            if (e.code == "file_changed") throw SandboxError("workspace_conflict", "The folder file changed on the host; the original is kept.", true)
            throw e
        }
    }

    override fun delete(rel: String) {
        if (!writable) throw SandboxError("read_only", "This authorization is read-only.", true)
        if (!authorized()) throw SandboxError("workspace_revoked", "The folder authorization is no longer valid.", true)
        try {
            folders.delete(path(rel))
            synchronized(remembered) { remembered.remove(WorkspacePaths.normalize(rel)) }
        } catch (e: SandboxError) {
            if (e.code == "file_not_found") return
            if (e.code == "unsupported") throw SandboxError("provider_unsupported", "This folder provider cannot delete files.", false)
            throw e
        }
    }

    override fun mkdir(rel: String) {
        if (!writable) return
        if (!authorized()) throw SandboxError("workspace_revoked", "The folder authorization is no longer valid.", true)
        try {
            folders.createDirectory(path(rel))
        } catch (e: SandboxError) {
            if (e.code == "file_exists") return
            if (e.code == "unsupported") throw SandboxError("provider_unsupported", "This folder provider cannot create folders.", false)
            throw e
        }
    }

    override fun version(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        for (entry in list()) {
            digest.update(entry.path.toByteArray(Charsets.UTF_8)); digest.update(0)
            digest.update((if (entry.directory) "d" else "f").toByteArray())
            digest.update(entry.size.toString().toByteArray())
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
