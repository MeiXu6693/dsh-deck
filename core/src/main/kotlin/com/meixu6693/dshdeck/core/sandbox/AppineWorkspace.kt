package com.meixu6693.dshdeck.core.sandbox

import com.meixu6693.dshdeck.core.cap.sandbox.FolderFiles
import com.meixu6693.dshdeck.core.workspace.SandboxError
import com.meixu6693.dshdeck.core.workspace.WorkspaceFileGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

data class WorkspaceEntry(val path: String, val directory: Boolean, val size: Long)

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
                out += WorkspaceEntry(rel, directory = false, attrs.size())
                return java.nio.file.FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: java.nio.file.Path, exc: IOException): java.nio.file.FileVisitResult {
                throw SandboxError("workspace_read_failed", "The authorized folder could not be read.", true)
            }
        })
        out.sortedBy { it.path }
    }

    override fun read(rel: String): ByteArray? {
        val path = WorkspacePaths.normalize(rel)
        if (!authorized()) throw SandboxError("workspace_revoked", "The folder authorization is no longer valid.", true)
        return try {
            gate.openRead(root, path).use { g ->
                if (g.size > MAX_FILE_BYTES) throw SandboxError("file_too_large", "A file exceeds the snapshot limit.", false)
                g.read(0, g.size.toInt())
            }
        } catch (e: SandboxError) {
            if (e.code == WorkspaceFileGate.FILE_NOT_FOUND) null else throw e
        } catch (e: IOException) {
            throw SandboxError("workspace_read_failed", "The file could not be read; the original is kept.", true)
        }
    }

    override fun write(rel: String, bytes: ByteArray) {
        val path = WorkspacePaths.normalize(rel)
        if (!writable) throw SandboxError("read_only", "This authorization is read-only.", true)
        if (!authorized()) throw SandboxError("workspace_revoked", "The folder authorization is no longer valid.", true)
        if (bytes.size > MAX_FILE_BYTES) throw SandboxError("file_too_large", "A file exceeds the snapshot limit.", false)
        try {
            gate.replace(root, path, bytes, preserveLinks = privateSnapshot)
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
            digest.update(entry.path.toByteArray(Charsets.UTF_8))
            digest.update(0)
            if (!entry.directory) {
                val path = java.nio.file.Paths.get(root.absolutePath, *entry.path.split('/').toTypedArray())
                val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                digest.update(entry.size.toString().toByteArray())
                digest.update(attrs.lastModifiedTime().toMillis().toString().toByteArray())
                digest.update(attrs.fileKey()?.toString()?.toByteArray() ?: ByteArray(0))
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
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

/** Store file operations. Content goes through the upstream file interface only. */
interface WorkspaceStoreFs {
    suspend fun write(store: File, path: String, bytes: ByteArray, mode: Int = 384)
    suspend fun writeBatch(store: File, batch: Map<String, ByteArray>) {
        for ((path, bytes) in batch) write(store, path, bytes)
    }
    /** Null means absent; IOException means a read failure. */
    suspend fun read(store: File, path: String): ByteArray?
    /** Null means the public interface cannot enumerate the store. */
    suspend fun list(store: File, root: String): StoreListing?
}

class NativeWorkspaceStoreFs(private val runtime: AppineRuntime) : WorkspaceStoreFs {
    override suspend fun write(store: File, path: String, bytes: ByteArray, mode: Int) =
        withContext(Dispatchers.IO) { runtime.writeFile(store, path, bytes, mode, overwrite = true) }

    override suspend fun writeBatch(store: File, batch: Map<String, ByteArray>) =
        withContext(Dispatchers.IO) { runtime.writeSnapshotBatch(store, batch) }

    override suspend fun read(store: File, path: String): ByteArray? =
        withContext(Dispatchers.IO) { runtime.readFile(store, path) }

    override suspend fun list(store: File, root: String): StoreListing = runtime.listStore(store, root)
}

data class WorkspaceSnapshotFile(val size: Long, val sha256: String)

class AppineWorkspace(
    val domain: String,
    private val backend: WorkspaceBackend,
    private val store: File,
    private val files: WorkspaceStoreFs,
    private val guestRoot: String = "/workspace",
    private val journal: File? = null,
    private val maxFiles: Int = (backend as? LocalWorkspaceBackend)?.fileLimit ?: LocalWorkspaceBackend.MAX_FILES,
    private val maxBytes: Long = 512L shl 20,
    // Partial import is only available for a private tree with a user notification.
    private val onPrivateOverflow: ((Int) -> Unit)? = null,
    private val onCloseSessions: suspend () -> Unit = {},
) {
    private val lock = Mutex()
    @Volatile private var authorized = false
    private var version = 0L
    private var baseBackendVersion: String? = null
    private var manifest: Map<String, WorkspaceSnapshotFile> = emptyMap()
    private var hostOnly: Set<String> = emptySet()
    private var activeSessions = 0

    val currentVersion: Long get() = version

    suspend fun open() = lock.withLock {
        if (!backend.authorized()) throw SandboxError("workspace_revoked", "The folder authorization is no longer valid.", true)
        authorized = false
        recoverJournal()
        authorized = true
        manifest = emptyMap()
        hostOnly = emptySet()
        baseBackendVersion = null
        version = 0
    }

    /** Snapshot the authorized host directory into the store through the upstream writeFile interface. */
    suspend fun snapshot(): Long = lock.withLock {
        if (!authorized) throw SandboxError("workspace_revoked", "The folder authorization is no longer valid.", true)
        if (!backend.authorized()) throw SandboxError("workspace_revoked", "The folder authorization is no longer valid.", true)
        if (activeSessions != 0) throw SandboxError("sessions_active", "A session is still using the snapshot.", true)
        if (backend is LocalWorkspaceBackend && backend.privateSnapshot) {
            val entries = backend.list()
            snapshotPrivate(entries, backend.versionOf(entries))
            return@withLock version
        }
        val initial = backend.version()
        val entries = backend.list()
        var totalBytes = 0L
        var fileCount = 0
        val staged = LinkedHashMap<String, Pair<ByteArray, WorkspaceSnapshotFile>>()
        for (entry in entries) {
            val rel = WorkspacePaths.normalize(entry.path)
            if (entry.directory) continue
            if (++fileCount > maxFiles) throw SandboxError("quota_exceeded", "Too many files in the workspace.", false)
            val bytes = backend.read(rel)
                ?: throw SandboxError("workspace_conflict", "A file disappeared while snapshotting; nothing was written.", true)
            if (bytes.size > LocalWorkspaceBackend.MAX_FILE_BYTES) {
                throw SandboxError("file_too_large", "A file exceeds the snapshot limit.", false)
            }
            totalBytes += bytes.size
            if (totalBytes > maxBytes) throw SandboxError("quota_exceeded", "The workspace exceeds its byte quota.", false)
            staged[rel] = bytes to WorkspaceSnapshotFile(bytes.size.toLong(), WorkspacePaths.sha256(bytes))
        }
        if (initial != backend.version()) throw SandboxError("workspace_conflict", "Host files changed during snapshot.", true)
        baseBackendVersion = null
        for ((rel, pair) in staged) {
            try {
                files.write(store, WorkspacePaths.join(guestRoot, rel), pair.first)
            } catch (e: IOException) {
                throw SandboxError("workspace_write_failed", "The snapshot could not be written to the store.", true)
            }
        }
        baseBackendVersion = initial
        manifest = staged.mapValues { it.value.second }
        version++
        version
    }

    // Preflight before writing. Keep only digests and one small batch (or one large
    // file) live. A failed import must never become a baseline for writeback.
    private suspend fun snapshotPrivate(entries: List<WorkspaceEntry>, initial: String) {
        baseBackendVersion = null
        // Keep all files in the host version check, including deferred ones. The
        // order is deterministic and favours small configs over large artifacts.
        val deferred = HashSet<String>()
        var count = 0
        var remaining = maxBytes
        for (entry in entries.filterNot { it.directory }.sortedBy { it.size }) {
            val tooLarge = entry.size > LocalWorkspaceBackend.MAX_FILE_BYTES
            if (tooLarge || count >= maxFiles || entry.size > remaining) {
                if (onPrivateOverflow == null) {
                    if (tooLarge) throw SandboxError("file_too_large", "A file exceeds the snapshot limit.", false)
                    throw SandboxError("quota_exceeded", "The private workspace exceeds its quota.", false)
                }
                deferred.add(entry.path)
                continue
            }
            remaining -= entry.size
            count++
        }
        val next = LinkedHashMap<String, WorkspaceSnapshotFile>()
        val batch = LinkedHashMap<String, ByteArray>()
        var size = 0
        val batchBytes = 2 shl 20
        suspend fun flush() {
            if (batch.isEmpty()) return
            if (!authorized || !backend.authorized()) throw SandboxError("workspace_revoked", "The folder authorization is no longer valid.", true)
            try {
                files.writeBatch(store, batch)
            } catch (e: IOException) {
                throw SandboxError("workspace_write_failed", "The snapshot could not be written to the store.", true)
            }
            batch.clear()
            size = 0
        }
        for (entry in entries) {
            if (entry.directory || entry.path in deferred) continue
            if (batch.size >= 64 || size + entry.size > batchBytes) flush()
            val rel = entry.path
            val bytes = try {
                backend.read(rel)
            } catch (e: SandboxError) {
                // Never copy a multiply-linked inode. The same gate rejects any writeback to it.
                if (e.code == WorkspaceFileGate.LINKED_FILE) continue
                throw e
            }
            if (bytes == null || bytes.size.toLong() != entry.size) {
                throw SandboxError("workspace_conflict", "Host files changed during snapshot.", true)
            }
            next[rel] = WorkspaceSnapshotFile(entry.size, WorkspacePaths.sha256(bytes))
            batch[WorkspacePaths.join(guestRoot, rel)] = bytes
            size += bytes.size
        }
        flush()
        if (!authorized || !backend.authorized() || initial != backend.version()) {
            throw SandboxError("workspace_conflict", "Authorization or host files changed during snapshot.", true)
        }
        if (deferred.isNotEmpty()) onPrivateOverflow?.invoke(deferred.size)
        hostOnly = deferred
        manifest = next
        baseBackendVersion = initial
        version++
    }

    /** Mark a guest session active; writeback is refused while any session remains open. */
    suspend fun beginSession() = lock.withLock {
        if (!authorized || !backend.authorized()) throw SandboxError("workspace_revoked", "The folder authorization is no longer valid.", true)
        activeSessions++
    }

    suspend fun endSession() = lock.withLock {
        if (activeSessions > 0) activeSessions--
    }

    suspend fun revoke() {
        authorized = false
        runCatching { onCloseSessions() }
    }

    /**
     * Close related sessions, re-check authorization and host version, read guest changes
     * through the upstream readFile interface and apply them with rollback. Any ambiguity
     * (read failure, link, unauthorized change, unsupported delete on store side) keeps the
     * original host files untouched.
     */
    suspend fun commit(): Long = lock.withLock {
        if (!authorized) throw SandboxError("workspace_revoked", "The folder authorization is no longer valid.", true)
        onCloseSessions()
        if (activeSessions > 0) throw SandboxError("sessions_active", "Related sessions are still open.", true)
        if (!backend.authorized()) throw SandboxError("workspace_revoked", "The folder authorization is no longer valid.", true)
        val expected = baseBackendVersion ?: throw SandboxError("workspace_conflict", "No complete snapshot.", true)
        if (backend.version() != expected) {
            throw SandboxError("workspace_conflict", "The host folder changed since the snapshot; the original is kept.", true)
        }
        val listing = files.list(store, guestRoot)
            ?: throw SandboxError("provider_unsupported", "The Appine public file interface cannot enumerate the store workspace.", false)
        if (listing.links.isNotEmpty()) {
            throw SandboxError("link_not_allowed", "The guest created symbolic links; nothing was written back.", true)
        }
        var totalBytes = 0L
        val guest = LinkedHashMap<String, WorkspaceSnapshotFile>()
        val writes = LinkedHashMap<String, ByteArray>()
        for (raw in listing.files) {
            val rel = WorkspacePaths.normalize(raw)
            // Even stale guest copies must not be read, journalled or written over
            // an excluded host file. A guest directory can have that same name.
            if (backend is LocalWorkspaceBackend && backend.isCache(rel)) continue
            if (hostOnly.isNotEmpty()) {
                var path = rel
                while (path !in hostOnly && '/' in path) path = path.substringBeforeLast('/')
                if (path in hostOnly) continue
            }
            if (guest.size >= maxFiles) throw SandboxError("quota_exceeded", "The workspace contains too many files.", false)
            val bytes = try {
                files.read(store, WorkspacePaths.join(guestRoot, rel))
                    ?: throw SandboxError("workspace_read_failed", "A guest file read failed; the original is kept.", true)
            } catch (e: IOException) {
                throw SandboxError("workspace_read_failed", "A guest file read failed; the original is kept.", true)
            }
            if (bytes.size > LocalWorkspaceBackend.MAX_FILE_BYTES) {
                throw SandboxError("file_too_large", "A guest file exceeds the writeback limit; the original is kept.", false)
            }
            totalBytes += bytes.size
            if (totalBytes > maxBytes) throw SandboxError("quota_exceeded", "The guest workspace exceeds its quota; the original is kept.", false)
            val sha = WorkspacePaths.sha256(bytes)
            guest[rel] = WorkspaceSnapshotFile(bytes.size.toLong(), sha)
            if (manifest[rel]?.sha256 != sha) writes[rel] = bytes
        }
        val deletes = mutableListOf<String>()
        for (rel in manifest.keys) {
            if (rel !in guest) deletes += rel
        }
        if (deletes.isNotEmpty() && !listing.confirmsDeletion) {
            throw SandboxError("workspace_conflict", "Guest file absence cannot authorize host deletion.", true)
        }
        if (!authorized || !backend.authorized() || backend.version() != expected) {
            throw SandboxError("workspace_conflict", "Authorization or host files changed during writeback.", true)
        }
        if (writes.isEmpty() && deletes.isEmpty()) {
            manifest = guest
            baseBackendVersion = backend.version()
            version++
            return@withLock version
        }
        // Save every affected host file before mutating, so failure can restore the exact original bytes.
        val old = LinkedHashMap<String, ByteArray?>()
        for (rel in writes.keys + deletes) {
            old[rel] = try {
                backend.read(rel)
            } catch (e: SandboxError) {
                throw SandboxError("workspace_read_failed", "A host file could not be read before writeback; the original is kept.", true)
            } catch (e: IOException) {
                throw SandboxError("workspace_read_failed", "A host file could not be read before writeback; the original is kept.", true)
            }
        }
        if (!backend.writable) throw SandboxError("read_only", "The host folder is read-only.", true)
        if (backend.version() != expected) throw SandboxError("workspace_conflict", "Host files changed while preparing rollback.", true)
        journal?.let { writeJournal(it, old) }
        val applied = mutableListOf<String>()
        try {
            for ((rel, bytes) in writes) {
                if (!authorized || !backend.authorized()) throw SandboxError("workspace_revoked", "The folder authorization was revoked during writeback.", true)
                backend.write(rel, bytes)
                applied += rel
            }
            for (rel in deletes) {
                if (!authorized || !backend.authorized()) throw SandboxError("workspace_revoked", "The folder authorization was revoked during writeback.", true)
                backend.delete(rel)
                applied += rel
            }
            if (!authorized || !backend.authorized()) throw SandboxError("workspace_revoked", "The folder authorization was revoked during writeback.", true)
            journal?.delete()
            manifest = guest
            baseBackendVersion = backend.version()
            version++
            version
        } catch (failure: Throwable) {
            var rollbackError: Throwable? = null
            for (rel in applied.asReversed()) {
                val previous = old[rel]
                try {
                    if (previous == null) backend.delete(rel) else backend.write(rel, previous)
                } catch (e: Throwable) {
                    if (rollbackError == null) rollbackError = e else rollbackError.addSuppressed(e)
                }
            }
            if (rollbackError == null) journal?.delete()
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            if (rollbackError != null) {
                val error = SandboxError("workspace_rollback_failed", "Writeback failed and rollback also failed; inspect the host folder.", false)
                error.addSuppressed(failure)
                error.addSuppressed(rollbackError)
                throw error
            }
            throw failure
        }
    }

    private fun writeJournal(file: File, old: Map<String, ByteArray?>) {
        val entries = buildJsonArray {
            for ((rel, bytes) in old) {
                add(buildJsonObject {
                    put("path", rel)
                    if (bytes == null) put("existed", false)
                    else {
                        put("existed", true)
                        put("base64", Base64.getEncoder().encodeToString(bytes))
                    }
                })
            }
        }
        val body = buildJsonObject { put("domain", domain); put("version", version); put("entries", entries) }.toString()
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(body)
        java.nio.file.Files.move(
            tmp.toPath(), file.toPath(),
            StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING,
        )
    }

    private fun recoverJournal() {
        val file = journal ?: return
        if (!file.exists()) return
        if (!file.isFile || !backend.writable) throw IOException("Cannot recover workspace journal")
        val root = Json.parseToJsonElement(file.readText()).jsonObject
        if (root["domain"]?.jsonPrimitive?.contentOrNull != domain) throw IOException("Foreign workspace journal")
        val entries = root["entries"] as? JsonArray ?: throw IOException("Missing recovery entries")
        val changes = linkedMapOf<String, ByteArray?>()
        for (element in entries) {
            val row = element.jsonObject
            val rel = WorkspacePaths.normalize(row.getValue("path").jsonPrimitive.contentOrNull
                ?: throw IOException("Missing recovery path"))
            if (rel in changes) throw IOException("Duplicate recovery path")
            val existed = row.getValue("existed").jsonPrimitive.booleanOrNull
                ?: throw IOException("Invalid recovery operation")
            changes[rel] = if (existed) Base64.getDecoder().decode(
                row.getValue("base64").jsonPrimitive.contentOrNull ?: throw IOException("Missing recovery bytes")
            ) else null
        }
        for ((rel, bytes) in changes) {
            if (!backend.authorized()) throw IOException("Authorization revoked during recovery")
            if (bytes == null) backend.delete(rel) else backend.write(rel, bytes)
        }
        Files.delete(file.toPath())
    }
}

/** Binds authorization domains to stores; two writable domains may never share a store. */
class AppineWorkspaceRegistry {
    private val bindings = HashMap<String, String>()
    private val writableStores = HashMap<String, String>()

    @Synchronized
    fun bind(domain: String, store: File, writable: Boolean) {
        require(domain.isNotBlank())
        val key = store.canonicalPath
        if (writable) {
            val owner = writableStores[key]
            if (owner != null && owner != domain) {
                throw SandboxError("store_conflict", "Different authorization domains cannot share a writable store.", false)
            }
            writableStores[key] = domain
        }
        bindings[domain] = key
    }

    @Synchronized
    fun revoke(domain: String) {
        val store = bindings.remove(domain) ?: return
        if (writableStores[store] == domain) writableStores.remove(store)
    }

    @Synchronized
    fun storeOf(domain: String): String? = bindings[domain]
}
