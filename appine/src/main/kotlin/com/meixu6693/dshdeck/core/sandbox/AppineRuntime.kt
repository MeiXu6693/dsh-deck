package com.meixu6693.dshdeck.core.sandbox

import io.github.mthli.appine.Native
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** One result of a non-interactive guest command. Output is the merged PTY stream. */
class AppineCommandOutcome(
    val exitCode: Int,
    val output: ByteArray,
    val droppedBytes: Long,
    val timedOut: Boolean,
    val durationMs: Long,
)

class MachineLease internal constructor(val machine: Long, private val onRelease: () -> Unit) {
    private val released = AtomicBoolean(false)
    fun release() {
        if (released.compareAndSet(false, true)) onRelease()
    }
}

/** Host-side manager of Appine machines. One machine is shared by all consoles of one store. */
class AppineRuntime(private val driver: AppineDriver = NativeAppineDriver) {
    private class Shared(val store: File) {
        var machine: Long = 0
        var references: Int = 0
    }

    private val lock = Any()
    private val stores = HashMap<String, Shared>()

    private fun acquire(store: File): MachineLease {
        require(store.isDirectory) { "Appine store is not installed" }
        val key = store.canonicalPath
        val shared: Shared
        val machine: Long
        synchronized(lock) {
            shared = stores.getOrPut(key) { Shared(store) }
            if (shared.machine == 0L) {
                val started = driver.start(store.absolutePath, 1, false)
                check(started != 0L) { "Appine could not start the runtime store" }
                shared.machine = started
            }
            shared.references++
            machine = shared.machine
        }
        return MachineLease(machine) { release(shared) }
    }

    private fun release(shared: Shared) {
        var stop = 0L
        synchronized(lock) {
            if (shared.references > 0) shared.references--
            if (shared.references == 0 && shared.machine != 0L) {
                stop = shared.machine
                shared.machine = 0L
                stores.remove(shared.store.canonicalPath)
            }
        }
        if (stop != 0L) runCatching { driver.stop(stop) }
    }

    /** Stop all machines, e.g. before replacing the store or resetting it. */
    fun shutdownAll() {
        val machines = synchronized(lock) {
            val out = stores.values.mapNotNull { it.machine.takeIf { machine -> machine != 0L } }
            stores.clear()
            out
        }
        for (machine in machines) runCatching { driver.stop(machine) }
    }

    internal fun writeSnapshotBatch(store: File, batch: Map<String, ByteArray>) =
        driver.writeSnapshotBatch(store.absolutePath, batch)

    fun writeFile(store: File, path: String, data: ByteArray, mode: Int = 384, overwrite: Boolean = true) =
        driver.writeFile(store.absolutePath, path, data, mode, overwrite, 0, 0)

    /** Null means the file is absent; IOException means the store could not be read. */
    fun readFile(store: File, path: String): ByteArray? = driver.readFile(store.absolutePath, path)

    suspend fun run(
        store: File,
        argv: List<String>,
        cwd: String,
        env: Map<String, String>,
        timeoutMs: Long,
        outputLimit: Int = OUTPUT_LIMIT,
        onProgress: ((String) -> Unit)? = null,
    ): AppineCommandOutcome = withContext(Dispatchers.IO) {
        require(argv.isNotEmpty()) { "Empty command" }
        require(cwd.startsWith('/') && !cwd.contains('\u0000')) { "Invalid working directory" }
        val begin = System.nanoTime()
        val lease = acquire(store)
        val machine = lease.machine
        val console = driver.openConsole(machine, 24, 80)
        if (console < 0) {
            lease.release()
            throw IOException("Appine could not open a console")
        }
        val timeoutSec = if (timeoutMs > 0) ((timeoutMs + 999) / 1000).coerceIn(1, 3600) else 0
        val wrapped = buildList {
            add("sh"); add("-c"); add("cd \"\$1\" || exit 125; shift; exec \"\$@\"")
            add("--"); add(cwd)
            if (timeoutSec > 0) {
                add("/usr/bin/timeout"); add("-s"); add("TERM"); add(timeoutSec.toString())
            }
            addAll(argv)
        }
        val collector = BoundedOutput(outputLimit)
        val finished = CompletableDeferred<Int>()
        var reader: Thread? = null
        var waiter: Thread? = null
        var closed = false
        fun closeCommand() {
            if (closed) return
            closed = true
            runCatching { driver.closeConsole(machine, console) }
        }
        try {
            val pid = driver.spawn(machine, console, "/bin/sh", wrapped.toTypedArray(), AppineEnvironment.array(env))
            if (pid <= 0) throw IOException("Appine could not start the command")
            reader = thread(isDaemon = true, name = "deck-appine-output") {
                runCatching { readConsole(machine, console, collector, onProgress) }
            }
            waiter = thread(isDaemon = true, name = "deck-appine-wait") {
                val code = runCatching { driver.waitFor(machine, pid) }.getOrDefault(-1)
                finished.complete(code)
            }
            // The guest timeout is not a deadline for Native.waitFor. Use the monotonic
            // host clock as an independent bound, including when guest timers stall.
            var expired = false
            while (!finished.isCompleted) {
                currentCoroutineContext().ensureActive()
                val elapsed = (System.nanoTime() - begin) / 1_000_000
                if (timeoutMs > 0 && elapsed >= timeoutMs) {
                    expired = !finished.isCompleted
                    if (expired) closeCommand()
                    break
                }
                Thread.sleep(20)
            }
            val code = if (expired) 124 else finished.getCompleted()
            if (!expired) reader.join(READER_GRACE_MS)
            val duration = (System.nanoTime() - begin) / 1_000_000
            val (bytes, dropped) = collector.snapshot()
            val timedOut = expired || (timeoutSec > 0 && code == 124 && duration >= timeoutSec * 1000L - 100)
            AppineCommandOutcome(
                exitCode = code,
                output = bytes,
                droppedBytes = dropped,
                timedOut = timedOut,
                durationMs = duration,
            )
        } catch (cancelled: CancellationException) {
            // The public Appine API has no per-process kill. Send Ctrl-C through the PTY and close
            // the console; this is best effort and documented as a public-interface limitation.
            runCatching { writeAll(machine, console, byteArrayOf(3)) }
            closeCommand()
            throw cancelled
        } finally {
            closeCommand()
            // release() stops only an unshared machine. Never stop a different session.
            lease.release()
            runCatching { reader?.join(250) }
            runCatching { waiter?.join(250) }
        }
    }

    private fun readConsole(machine: Long, console: Int, collector: BoundedOutput, onProgress: ((String) -> Unit)?) {
        val line = StringBuilder()
        val buffer = ByteArray(4096)
        while (true) {
            val count = driver.read(machine, console, buffer)
            if (count <= 0) break
            collector.append(buffer, count)
            if (onProgress != null) for (i in 0 until count) {
                val c = buffer[i].toInt().toChar()
                if (c == '\n' || c == '\r') {
                    if (line.isNotEmpty()) runCatching { onProgress(line.toString()) }
                    line.clear()
                } else if (line.length < 4096) line.append(c)
            }
        }
    }

    internal fun writeAll(machine: Long, console: Int, data: ByteArray) {
        var offset = 0
        while (offset < data.size) {
            val n = driver.write(machine, console, data, offset, data.size - offset)
            if (n <= 0) throw IOException("Appine console write failed")
            offset += n
        }
    }

    /** Lists regular files and links below [root] inside the guest store by running find there. */
    suspend fun listStore(store: File, root: String): StoreListing {
        // NUL framing preserves spaces and lets us reject embedded control characters.
        val script = "set -e; cd \"\$1\"; printf 'FILES\\000'; " +
            "find . -type f -print0; printf 'OTHER\\000'; " +
            "find . ! -type f ! -type d -print0; printf 'END\\000'"
        val result = run(store, listOf("/bin/sh", "-c", script, "sh", root),
            "/", AppineEnvironment.base(network = false), timeoutMs = 30_000, outputLimit = 8 shl 20)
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

    suspend fun openShell(store: File, cwd: String, cols: Int, rows: Int, env: Map<String, String>): AppineShell {
        val lease = acquire(store)
        val machine = lease.machine
        val console = driver.openConsole(machine, rows.coerceIn(1, 1000), cols.coerceIn(1, 1000))
        if (console < 0) {
            lease.release()
            throw IOException("Appine could not open a terminal")
        }
        val wrapped = arrayOf(
            "sh", "-c", "cd \"\$1\" || exit 125; shift; exec \"\$@\"", "--", cwd,
            "/bin/bash", "--noprofile", "--norc", "-i",
        )
        val pid = try {
            driver.spawn(machine, console, "/bin/sh", wrapped, AppineEnvironment.array(env))
        } catch (failure: Throwable) {
            runCatching { driver.closeConsole(machine, console) }
            lease.release()
            throw failure
        }
        if (pid <= 0) {
            runCatching { driver.closeConsole(machine, console) }
            lease.release()
            throw IOException("Appine could not start the terminal")
        }
        val shell = AppineShell(this, driver, lease, console, pid, rows, cols)
        shell.begin()
        return shell
    }

    /**
     * Long-lived stdio process. The public API only exposes a PTY console, so stderr is
     * redirected by the guest shell to a store file and polled separately; stdout stays on
     * the PTY after the guest disables line discipline echo/opost. This is not a native
     * independent pipe: it is documented as a file-backed stderr stream.
     */
    suspend fun openProcess(store: File, argv: List<String>, cwd: String, env: Map<String, String>): AppineProcess {
        require(argv.isNotEmpty())
        val lease = acquire(store)
        val machine = lease.machine
        val console = driver.openConsole(machine, 24, 80)
        if (console < 0) {
            lease.release()
            throw IOException("Appine could not open a console")
        }
        val errPath = "/tmp/deck-stdio-${UUID.randomUUID()}.err"
        val script = "cd \"\$1\" || exit 125; shift; err=\$1; shift; " +
            "stty -echo -icanon -opost 2>/dev/null; exec \"\$@\" 2>\"\$err\""
        val wrapped = arrayOf("sh", "-c", script, "--", cwd, errPath) + argv.toTypedArray()
        val pid = try {
            driver.spawn(machine, console, "/bin/sh", wrapped, AppineEnvironment.array(env))
        } catch (failure: Throwable) {
            runCatching { driver.closeConsole(machine, console) }
            lease.release()
            throw failure
        }
        if (pid <= 0) {
            runCatching { driver.closeConsole(machine, console) }
            lease.release()
            throw IOException("Appine could not start the process")
        }
        val process = AppineProcess(this, driver, store, lease, console, pid, errPath)
        process.begin()
        return process
    }

    companion object {
        const val OUTPUT_LIMIT = 1 shl 20
        const val READER_GRACE_MS = 2_000L
    }
}


data class StoreListing(val files: List<String>, val links: List<String>, val confirmsDeletion: Boolean = true)

class BoundedOutput(private val limit: Int = AppineRuntime.OUTPUT_LIMIT) {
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
