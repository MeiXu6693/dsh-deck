package com.meixu6693.dshdeck.core.sandbox

import com.meixu6693.dshdeck.core.workspace.SandboxError
import com.meixu6693.dshdeck.core.workspace.WorkspaceFileGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64

/** Store file operations. Content goes through the upstream file interface only. */
interface WorkspaceStoreFs {
    suspend fun write(store: File, path: String, bytes: ByteArray, mode: Int = 384)
    suspend fun writeBatch(store: File, batch: Map<String, ByteArray>) {
        for ((path, bytes) in batch) write(store, path, bytes)
    }
    /** Discard only unmodified guest copies of previously imported files. */
    suspend fun discardSnapshot(store: File, root: String, expected: Map<String, WorkspaceSnapshotFile>)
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

    override suspend fun discardSnapshot(store: File, root: String, expected: Map<String, WorkspaceSnapshotFile>) {
        // The public Appine file interface has no unlink. Run the guest's installed
        // Python with an argument vector, without resolving guest paths on Android.
        for (batch in expected.entries.chunked(32)) {
            val argv = listOf("/usr/bin/python3", "-I", "-S", "-c", DISCARD, root) +
                batch.flatMap { (rel, entry) -> listOf(WorkspacePaths.normalize(rel), entry.sha256) }
            val outcome = runtime.run(store, argv, "/", AppineEnvironment.base(network = false), 30_000)
            if (outcome.timedOut || outcome.exitCode != 0) throw IOException("Cannot discard stale guest copies")
        }
    }

    internal companion object {
        // Hold each directory by descriptor. A missing copy is already clean.
        val DISCARD = """
            import hashlib, os, stat, sys
            directory = os.O_DIRECTORY | os.O_NOFOLLOW
            root = os.open(sys.argv[1], directory)
            for path, digest in zip(sys.argv[2::2], sys.argv[3::2], strict=True):
                *parents, name = path.split("/")
                fd = os.dup(root)
                try:
                    for part in parents:
                        child = os.open(part, directory, dir_fd=fd)
                        os.close(fd)
                        fd = child
                    before = os.stat(name, dir_fd=fd, follow_symlinks=False)
                    if not stat.S_ISREG(before.st_mode) or before.st_nlink != 1:
                        sys.exit(1)
                    with os.fdopen(os.open(name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=fd), "rb") as stream:
                        checksum = hashlib.sha256()
                        for block in iter(lambda: stream.read(65536), b""):
                            checksum.update(block)
                        if checksum.hexdigest() != digest:
                            sys.exit(1)
                    after = os.stat(name, dir_fd=fd, follow_symlinks=False)
                    if not os.path.samestat(before, after) or before.st_ctime_ns != after.st_ctime_ns:
                        sys.exit(1)
                    os.unlink(name, dir_fd=fd)
                except FileNotFoundError:
                    pass
                finally:
                    os.close(fd)
        """.trimIndent()
    }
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
) {
    private val lock = Mutex()
    @Volatile private var authorized = false
    private var version = 0L
    private var baseBackendVersion: String? = null
    private var manifest: Map<String, WorkspaceSnapshotFile> = emptyMap()
    // Metadata of the host files that produced [manifest]. Only files present in both maps
    // may skip a content read on the next snapshot.
    private var hostStamps: Map<String, String> = emptyMap()
    // Internal invariant: since the last successful snapshot/commit the store still matches
    // [manifest] for every manifest path. Any failure, revoke, open or cancellation clears it
    // so the next snapshot falls back to a full read and repair.
    @Volatile private var storeSynced = false
    private var hostOnly: Set<String> = emptySet()
    private var activeSessions = 0
    private var writeBackPending = false

    val currentVersion: Long get() = version

    suspend fun open() = lock.withLock {
        requireIdle()
        authorized = false
        baseBackendVersion = null
        storeSynced = false
        hostStamps = emptyMap()
        if (!backend.authorized()) throw SandboxError("workspace_revoked", "The folder authorization is no longer valid.", true)
        recoverJournal()
        authorized = true
        manifest = emptyMap()
        hostOnly = emptySet()
        writeBackPending = false
        version = 0
    }

    /** Snapshot the authorized host directory into the store through the upstream writeFile interface. */
    suspend fun snapshot(): Long = lock.withLock { snapshotLocked() }

    private suspend fun snapshotLocked(): Long {
        requireIdle()
        baseBackendVersion = null
        val trusted = storeSynced
        storeSynced = false
        if (!authorized) throw SandboxError("workspace_revoked", "The folder authorization is no longer valid.", true)
        if (!backend.authorized()) throw SandboxError("workspace_revoked", "The folder authorization is no longer valid.", true)
        if (backend is LocalWorkspaceBackend && backend.privateSnapshot) {
            val entries = backend.list()
            snapshotPrivate(entries, backend.versionOf(entries), trusted)
            return version
        }
        val initial = backend.version()
        val entries = backend.list()
        var totalBytes = 0L
        var fileCount = 0
        val next = LinkedHashMap<String, WorkspaceSnapshotFile>()
        val nextStamps = LinkedHashMap<String, String>()
        val writes = LinkedHashMap<String, ByteArray>()
        for (entry in entries) {
            val rel = WorkspacePaths.normalize(entry.path)
            if (entry.directory) continue
            if (rel in next) throw SandboxError("workspace_conflict", "Duplicate host file.", true)
            if (++fileCount > maxFiles) throw SandboxError("quota_exceeded", "Too many files in the workspace.", false)
            val stamp = entry.stamp
            val cached = if (trusted && stamp != null && hostStamps[rel] == stamp) {
                manifest[rel]?.takeIf { it.size == entry.size }
            } else null
            if (cached != null) {
                totalBytes += cached.size
                if (totalBytes > maxBytes) throw SandboxError("quota_exceeded", "The workspace exceeds its byte quota.", false)
                next[rel] = cached
                nextStamps[rel] = stamp!!
                continue
            }
            val bytes = backend.read(rel)
                ?: throw SandboxError("workspace_conflict", "A file disappeared while snapshotting; nothing was written.", true)
            if (bytes.size > LocalWorkspaceBackend.MAX_FILE_BYTES) {
                throw SandboxError("file_too_large", "A file exceeds the snapshot limit.", false)
            }
            totalBytes += bytes.size
            if (totalBytes > maxBytes) throw SandboxError("quota_exceeded", "The workspace exceeds its byte quota.", false)
            next[rel] = WorkspaceSnapshotFile(bytes.size.toLong(), WorkspacePaths.sha256(bytes))
            writes[rel] = bytes
            if (stamp != null) nextStamps[rel] = stamp
        }
        verifyBaseline(initial)
        for ((rel, bytes) in writes) {
            if (!authorized || !backend.authorized()) throw SandboxError("workspace_revoked", "Folder access ended.", true)
            try {
                files.write(store, WorkspacePaths.join(guestRoot, rel), bytes)
            } catch (e: IOException) {
                throw SandboxError("workspace_write_failed", "The snapshot could not be written to the store.", true)
            }
        }
        return finishSnapshot(initial, next, nextStamps)
    }

    private fun verifyBaseline(initial: String) {
        if (!authorized || !backend.authorized()) throw SandboxError("workspace_revoked", "Folder access ended.", true)
        if (backend.version() != initial) throw SandboxError("workspace_conflict", "Host files changed during snapshot.", true)
    }

    private suspend fun finishSnapshot(
        initial: String,
        next: Map<String, WorkspaceSnapshotFile>,
        nextStamps: Map<String, String>,
        deferred: Set<String> = emptySet(),
    ): Long {
        verifyBaseline(initial)
        if (manifest.keys.any { it !in next }) {
            discardRemoved(next.keys)
            verifyBaseline(initial)
        }
        if (deferred.isNotEmpty()) onPrivateOverflow?.invoke(deferred.size)
        hostOnly = deferred
        baseBackendVersion = initial
        manifest = next
        hostStamps = nextStamps
        version++
        storeSynced = true
        return version
    }

    private suspend fun discardRemoved(current: Set<String>) {
        val removed = manifest.filterKeys { it !in current }
        if (removed.isEmpty()) return
        if (!authorized || !backend.authorized()) throw SandboxError("workspace_revoked", "Folder access ended.", true)
        try {
            files.discardSnapshot(store, guestRoot, removed)
        } catch (_: IOException) {
            throw SandboxError("workspace_conflict", "A deleted host file still has a changed or inaccessible guest copy.", true)
        }
    }

    // Preflight before writing. Keep only digests and one small batch (or one large
    // file) live. A failed import must never become a baseline for writeback.
    private suspend fun snapshotPrivate(entries: List<WorkspaceEntry>, initial: String, trusted: Boolean) {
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
        val nextStamps = LinkedHashMap<String, String>()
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
            val rel = entry.path
            val stamp = entry.stamp
            val cached = if (trusted && stamp != null && hostStamps[rel] == stamp) {
                manifest[rel]?.takeIf { it.size == entry.size }
            } else null
            if (cached != null) {
                next[rel] = cached
                nextStamps[rel] = stamp!!
                continue
            }
            if (batch.size >= 64 || size + entry.size > batchBytes) flush()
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
            if (stamp != null) nextStamps[rel] = stamp
            batch[WorkspacePaths.join(guestRoot, rel)] = bytes
            size += bytes.size
        }
        flush()
        finishSnapshot(initial, next, nextStamps, deferred)
    }

    private fun requireIdle() {
        if (activeSessions != 0) throw SandboxError("sessions_active", "A session is still using the snapshot.", true)
    }

    /** Long-lived guests share one snapshot. Never reimport over an active guest. */
    suspend fun beginSession() = lock.withLock {
        if (activeSessions == 0) snapshotLocked()
        if (!authorized || !backend.authorized()) throw SandboxError("workspace_revoked", "Folder access ended.", true)
        storeSynced = false
        activeSessions += 1
    }

    /** A failed launch releases its reservation without losing an earlier guest's work. */
    suspend fun endSession(writeBack: Boolean = true): Unit = lock.withLock {
        if (activeSessions == 0) return@withLock
        writeBackPending = writeBackPending || writeBack
        activeSessions -= 1
        if (activeSessions == 0 && writeBackPending) {
            writeBackPending = false
            commitLocked()
        }
    }

    fun revoke() {
        authorized = false
        storeSynced = false
    }

    suspend fun commit(): Long = lock.withLock { commitLocked() }

    /** Preflight changes and permissions before applying any host mutation. */
    private suspend fun commitLocked(): Long {
        requireIdle()
        storeSynced = false
        if (!authorized || !backend.authorized()) throw SandboxError("workspace_revoked", "The folder authorization is no longer valid.", true)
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
            if (rel in guest) throw SandboxError("workspace_conflict", "Duplicate guest file.", true)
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
            baseBackendVersion = expected
            version++
            storeSynced = true
            return version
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
        val undo = old.mapValues { (rel, bytes) -> Undo(bytes, guest[rel]?.sha256) }
        journal?.let { writeJournal(it, undo) }
        val attempted = mutableListOf<String>()
        try {
            for (rel in undo.keys) {
                if (!authorized || !backend.authorized()) throw SandboxError("workspace_revoked", "The folder authorization was revoked during writeback.", true)
                if (!backend.read(rel).contentEquals(old[rel])) {
                    throw SandboxError("workspace_conflict", "A host file changed before writeback.", true)
                }
                // A provider may persist the operation and then throw while closing.
                attempted += rel
                val bytes = writes[rel]
                if (bytes == null) backend.delete(rel) else backend.write(rel, bytes)
            }
            if (!authorized || !backend.authorized()) throw SandboxError("workspace_revoked", "The folder authorization was revoked during writeback.", true)
            val refreshed = hostStamps.toMutableMap()
            // A successful provider call can still leave the old bytes in place.
            // Only acknowledge the change after observing the requested result.
            for (rel in attempted) {
                val stamp = if (rel in writes) backend.entryStamp(rel) else null
                if (!backend.read(rel).contentEquals(writes[rel])) {
                    throw SandboxError("workspace_write_failed", "Host writeback could not be confirmed.", true)
                }
                if (stamp == null) refreshed.remove(rel) else refreshed[rel] = stamp
            }
            if (!authorized || !backend.authorized()) throw SandboxError("workspace_revoked", "Folder access ended.", true)
            val nextVersion = backend.version()
            journal?.let { Files.delete(it.toPath()) }
            hostStamps = refreshed
            manifest = guest
            baseBackendVersion = nextVersion
            version++
            storeSynced = true
            return version
        } catch (failure: Throwable) {
            var rollbackError: Throwable? = null
            for (rel in attempted.asReversed()) {
                try {
                    if (!authorized) throw IOException("Authorization revoked during rollback")
                    restore(rel, undo.getValue(rel))
                } catch (e: Throwable) {
                    if (rollbackError == null) rollbackError = e else rollbackError.addSuppressed(e)
                }
            }
            if (rollbackError == null) {
                val file = journal
                if (file != null) {
                    rollbackError = runCatching { Files.deleteIfExists(file.toPath()) }.exceptionOrNull()
                }
            }
            if (rollbackError != null) authorized = false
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

    private class Undo(val before: ByteArray?, val afterHash: String?)

    private fun restore(rel: String, undo: Undo) {
        if (!backend.authorized()) throw IOException("Authorization revoked during recovery")
        val current = backend.read(rel)
        if (current.contentEquals(undo.before)) return
        if (current?.let(WorkspacePaths::sha256) != undo.afterHash) {
            throw IOException("Host changed after writeback. Keep the recovery journal for review.")
        }
        if (undo.before == null) backend.delete(rel) else backend.write(rel, undo.before)
        if (!backend.read(rel).contentEquals(undo.before)) throw IOException("Workspace recovery could not be confirmed")
    }

    private fun writeJournal(file: File, undo: Map<String, Undo>) {
        val directory = file.absoluteFile.parentFile!!
        directory.mkdirs()
        if (file.exists()) throw IOException("A previous workspace recovery is pending")
        val tmp = Files.createTempFile(directory.toPath(), "workspace-", ".tmp")
        try {
            tmp.toFile().outputStream().use { output ->
                val writer = output.bufferedWriter()
                writer.write("""{"domain":""")
                writer.write(kotlinx.serialization.json.JsonPrimitive(domain).toString())
                writer.write(""","entries":[""")
                for ((index, entry) in undo.entries.withIndex()) {
                    if (index > 0) writer.write(",")
                    val (rel, change) = entry
                    writer.write(buildJsonObject {
                        put("path", rel)
                        put("after", change.afterHash ?: "deleted")
                        put("existed", change.before != null)
                        change.before?.let { put("base64", Base64.getEncoder().encodeToString(it)) }
                    }.toString())
                }
                writer.write("]}")
                writer.flush()
                output.fd.sync()
            }
            Files.move(tmp, file.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    private fun recoverJournal() {
        val file = journal ?: return
        if (!file.exists()) return
        if (Files.isSymbolicLink(file.toPath()) || !file.isFile || !backend.writable) throw IOException("Cannot recover workspace journal")
        val root = Json.parseToJsonElement(file.readText()).jsonObject
        if (root["domain"]?.jsonPrimitive?.contentOrNull != domain) throw IOException("Foreign workspace journal")
        val entries = root["entries"] as? JsonArray ?: throw IOException("Missing recovery entries")
        val changes = linkedMapOf<String, Undo>()
        for (element in entries) {
            val row = element.jsonObject
            val rel = WorkspacePaths.normalize(row.getValue("path").jsonPrimitive.contentOrNull
                ?: throw IOException("Missing recovery path"))
            if (rel in changes) throw IOException("Duplicate recovery path")
            val existed = row.getValue("existed").jsonPrimitive.booleanOrNull
                ?: throw IOException("Invalid recovery operation")
            val before = if (existed) Base64.getDecoder().decode(
                row.getValue("base64").jsonPrimitive.contentOrNull ?: throw IOException("Missing recovery bytes")
            ) else null
            val after = row["after"]?.jsonPrimitive?.contentOrNull ?: throw IOException("Missing writeback state")
            if (after != "deleted" && !after.matches(Regex("[0-9a-f]{64}"))) throw IOException("Invalid writeback state")
            changes[rel] = Undo(before, after.takeUnless { it == "deleted" })
        }
        for ((rel, undo) in changes.entries.reversed()) restore(rel, undo)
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
