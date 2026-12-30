package com.meixu6693.dshdeck.core.sandbox

import com.meixu6693.dshdeck.core.cap.sandbox.SandboxProcess
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxShell
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Deferred

/** One result of a non-interactive guest command. Output combines stdout and stderr. */
class AppineCommandOutcome(
    val exitCode: Int,
    val output: ByteArray,
    val droppedBytes: Long,
    val timedOut: Boolean,
    val durationMs: Long,
)

// Keep the public Appine result and environment types available to existing callers.
typealias GuestCommandOutcome = AppineCommandOutcome
typealias GuestEnvironment = AppineEnvironment

data class GuestCapabilities(val interactiveShell: Boolean = false, val phoneStorage: Boolean = false,
    val directoryBinds: Boolean = false)

/** One host directory mapped for the lifetime of a particular process and its children. */
data class GuestDirectory(val source: File, val target: String, val writable: Boolean = false)

interface GuestSession : Closeable {
    val exited: Deferred<Int>
    fun markRevoked()
}

interface GuestProcess : GuestSession, SandboxProcess
interface GuestShell : GuestSession, SandboxShell

class ArchiveMismatchException : IOException("Archive size or SHA-256 mismatch")

/** Optional private-store operations for backends with verified access to file modes. */
interface GuestWorkspaceFiles {
    fun readWorkspaceFile(store: File, path: String): WorkspaceData?
    fun preserveConflict(store: File, path: String, data: WorkspaceData)
}

/** A private Debian store. Paths other than store and archive are always guest paths. */
interface GuestRuntime {
    val capabilities: GuestCapabilities

    /** Independent session ownership for bootstrap and verification of a staged store. */
    fun isolated(): GuestRuntime
    fun shutdownAll()
    fun importRootfs(store: File, archive: File)
    fun writeFile(store: File, path: String, data: ByteArray, mode: Int = 384, overwrite: Boolean = true)
    fun writeVerifiedArchive(store: File, path: String, archive: File, bytes: Long, sha256: String): Unit =
        throw UnsupportedOperationException("Streaming archive import unavailable")

    suspend fun ensureWorkspaceDirectory(store: File, path: String) {
        val result = run(store, listOf("/bin/mkdir", "-p", path), "/",
            GuestEnvironment.base(network = false), 10_000)
        if (result.exitCode != 0) throw IOException("Cannot prepare guest working directory")
    }

    /** Null only for an absent file. A failed or incomplete read throws IOException. */
    fun readFile(store: File, path: String): ByteArray?
    fun writeSnapshotBatch(store: File, batch: Map<String, ByteArray>) {
        writeChangedFiles(batch, { readFile(store, it) }) { path, data -> writeFile(store, path, data) }
    }

    suspend fun run(
        store: File,
        argv: List<String>,
        cwd: String,
        env: Map<String, String>,
        timeoutMs: Long,
        outputLimit: Int = OUTPUT_LIMIT,
        onProgress: ((String) -> Unit)? = null,
    ): GuestCommandOutcome = run(store, argv, cwd, env, timeoutMs, {}, outputLimit, onProgress)

    /** Report a successful spawn before waiting. A cancelled command may already have written files. */
    suspend fun run(
        store: File, argv: List<String>, cwd: String, env: Map<String, String>, timeoutMs: Long,
        onStarted: () -> Unit,
        outputLimit: Int = OUTPUT_LIMIT,
        onProgress: ((String) -> Unit)? = null,
    ): GuestCommandOutcome

    suspend fun openProcess(store: File, argv: List<String>, cwd: String, env: Map<String, String>): GuestProcess

    suspend fun openWithDirectories(
        store: File, argv: List<String>, cwd: String, env: Map<String, String>, directories: List<GuestDirectory>,
    ): GuestProcess {
        require(directories.isEmpty()) { "Directory bindings unavailable" }
        return openProcess(store, argv, cwd, env)
    }

    suspend fun openShell(
        store: File, cwd: String, cols: Int, rows: Int, env: Map<String, String>,
    ): GuestShell = throw UnsupportedOperationException("Interactive shell unavailable")

    /** Lists regular files and links below [root] inside the guest store by running find there. */
    suspend fun listStore(store: File, root: String): StoreListing {
        // NUL framing preserves spaces and lets us reject embedded control characters.
        val script = "set -e; cd \"\$1\"; printf 'FILES\\000'; " +
            "find . -xdev -type f -print0; printf 'OTHER\\000'; " +
            "find . -xdev ! -type f ! -type d -print0; printf 'END\\000'"
        val result = run(store, listOf("/bin/sh", "-c", script, "sh", root),
            "/", GuestEnvironment.base(network = false), timeoutMs = 30_000, outputLimit = 8 shl 20)
        if (result.exitCode != 0 || result.timedOut || result.droppedBytes != 0L) {
            throw IOException("Incomplete workspace listing (exit ${result.exitCode})")
        }
        val records = Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(result.output))
            .toString().split('\u0000')
        val divider = records.indexOf("OTHER")
        if (records.first() != "FILES" || divider < 1 || divider >= records.size - 2 ||
            records.last() != "" || records[records.lastIndex - 1] != "END") {
            throw IOException("Malformed workspace listing")
        }
        val seen = HashSet<String>()
        fun paths(items: List<String>) = items.map {
            if (!it.startsWith("./") || !seen.add(it)) throw IOException("Invalid workspace entry")
            WorkspacePaths.normalize(it.substring(2))
        }
        return StoreListing(paths(records.subList(1, divider)),
            paths(records.subList(divider + 1, records.size - 2)), confirmsDeletion = false)
    }

    companion object {
        const val OUTPUT_LIMIT = 1 shl 20
    }
}

internal fun collectOutput(collector: BoundedOutput, onProgress: ((String) -> Unit)?, read: (ByteArray) -> Int) {
    val line = if (onProgress != null) ByteArrayOutputStream() else null
    fun flushLine() {
        if (line == null || line.size() == 0) return
        val text = line.toByteArray().decodeToString()
        line.reset()
        runCatching { onProgress?.invoke(text) }
    }
    val buffer = ByteArray(4096)
    while (true) {
        val count = read(buffer)
        if (count <= 0) break
        collector.append(buffer, count)
        if (line != null) for (i in 0 until count) {
            val b = buffer[i].toInt()
            if (b == '\n'.code || b == '\r'.code) flushLine()
            else if (line.size() < 16 * 1024) line.write(b)
        }
    }
    flushLine()
}

data class StoreListing(val files: List<String>, val links: List<String>, val confirmsDeletion: Boolean = false)

class BoundedOutput(private val limit: Int = GuestRuntime.OUTPUT_LIMIT) {
    private val out = ByteArrayOutputStream(minOf(limit, 64 * 1024))
    private var dropped = 0L

    @Synchronized
    fun append(bytes: ByteArray, count: Int) {
        val room = limit - out.size()
        if (room > 0) out.write(bytes, 0, minOf(count, room))
        if (count > room) dropped += count - maxOf(room, 0)
    }

    @Synchronized
    fun snapshot(): Pair<ByteArray, Long> = out.toByteArray() to dropped
}
