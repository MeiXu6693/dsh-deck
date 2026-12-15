package com.meixu6693.dshdeck.core.sandbox

import com.meixu6693.dshdeck.core.cap.sandbox.SandboxProcess
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxShell
import com.meixu6693.dshdeck.core.net.LocalHosts
import io.github.mthli.appine.Native
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/** The fixed public Appine interface from the upstream library; tests inject a fake. */
interface AppineDriver {
    fun importRootfs(store: String, tarball: String)
    fun start(store: String, tier: Int, gpu: Boolean): Long
    /** Appine allocates PTY IDs starting at zero. Native.openConsole reports failure with -1. */
    fun openConsole(machine: Long, rows: Int, cols: Int): Int
    fun spawn(machine: Long, console: Int, program: String, argv: Array<String>, env: Array<String>): Int
    fun writeFile(store: String, path: String, data: ByteArray, mode: Int, overwrite: Boolean, uid: Int, gid: Int)
    fun writeSnapshotBatch(store: String, batch: Map<String, ByteArray>) {
        for ((path, data) in batch) writeFile(store, path, data, 384, true, 0, 0)
    }
    fun readFile(store: String, path: String): ByteArray?
    fun write(machine: Long, console: Int, input: ByteArray, offset: Int, count: Int): Int
    fun resize(machine: Long, console: Int, rows: Int, cols: Int)
    fun closeConsole(machine: Long, console: Int)
    fun read(machine: Long, console: Int, buffer: ByteArray): Int
    fun waitFor(machine: Long, pid: Int): Int
    fun stop(machine: Long)
}

/** Compare with the live store. A child process may have modified it since the previous snapshot. */
internal inline fun writeChangedFiles(
    batch: Map<String, ByteArray>,
    read: (String) -> ByteArray?,
    write: (String, ByteArray) -> Unit,
) {
    for ((path, data) in batch) {
        if (read(path)?.contentEquals(data) != true) write(path, data)
    }
}

object NativeAppineDriver : AppineDriver {
    override fun importRootfs(store: String, tarball: String) = Native.importRootfs(store, tarball)
    override fun start(store: String, tier: Int, gpu: Boolean): Long = Native.start(store, tier, gpu)
    override fun openConsole(machine: Long, rows: Int, cols: Int): Int = Native.openConsole(machine, rows, cols)
    override fun spawn(machine: Long, console: Int, program: String, argv: Array<String>, env: Array<String>): Int =
        Native.spawn(machine, console, program, argv, env)
    override fun writeFile(store: String, path: String, data: ByteArray, mode: Int, overwrite: Boolean, uid: Int, gid: Int) =
        Native.writeFile(store, path, data, mode, overwrite, uid, gid)
    override fun writeSnapshotBatch(store: String, batch: Map<String, ByteArray>) {
        Native.withStore(store) { session ->
            writeChangedFiles(batch, { Native.storeReadFile(session, it) }) { path, data ->
                Native.storeWriteFile(session, path, data, 384, true, 0, 0)
            }
        }
    }
    override fun readFile(store: String, path: String): ByteArray? = Native.readFile(store, path)
    override fun write(machine: Long, console: Int, input: ByteArray, offset: Int, count: Int): Int =
        Native.write(machine, console, input, offset, count)
    override fun resize(machine: Long, console: Int, rows: Int, cols: Int) = Native.resize(machine, console, rows, cols)
    override fun closeConsole(machine: Long, console: Int) = Native.closeConsole(machine, console)
    override fun read(machine: Long, console: Int, buffer: ByteArray): Int = Native.read(machine, console, buffer)
    override fun waitFor(machine: Long, pid: Int): Int = Native.waitFor(machine, pid)
    override fun stop(machine: Long) = Native.stop(machine)
}

/** Builds the fixed environment given to guest programs; never inherits the Android process environment. */
object AppineEnvironment {
    val PATH = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
    val NO_PROXY = LocalHosts.NO_PROXY
    private val NAME = Regex("[A-Za-z_][A-Za-z0-9_]*")
    private val RESERVED = setOf(
        "PATH", "HOME", "LANG", "TMPDIR", "TZ", "TERM", "SHELL", "HISTFILE",
        "LD_PRELOAD", "LD_LIBRARY_PATH",
        "http_proxy", "https_proxy", "all_proxy", "no_proxy",
        "HTTP_PROXY", "HTTPS_PROXY", "ALL_PROXY", "NO_PROXY",
    )

    fun base(
        home: String = "/root",
        network: Boolean,
        proxy: String = "",
        extra: Map<String, String> = emptyMap(),
        terminal: Boolean = false,
    ): Map<String, String> = buildMap {
        put("PATH", PATH)
        put("HOME", home)
        put("LANG", "C.UTF-8")
        put("TMPDIR", "/tmp")
        put("TZ", AppineEnvironment.timezone())
        put("SHELL", "/bin/bash")
        if (terminal) {
            put("TERM", "xterm-256color")
            put("HISTFILE", "/dev/null")
        } else {
            put("TERM", "dumb")
        }
        if (network && proxy.isNotBlank()) {
            for (name in listOf("http_proxy", "https_proxy", "all_proxy")) {
                put(name, proxy)
                put(name.uppercase(), proxy)
            }
            put("no_proxy", NO_PROXY)
            put("NO_PROXY", NO_PROXY)
        }
        for ((name, value) in extra) {
            require(NAME.matches(name)) { "Invalid environment variable name" }
            require(name !in RESERVED || name == "HOME") { "Environment variable is reserved: $name" }
            require(!value.contains('\u0000')) { "Environment values cannot contain NUL" }
            put(name, value)
        }
    }

    fun timezone(zone: () -> ZoneId = ZoneId::systemDefault): String {
        val z = runCatching(zone).getOrNull() ?: return "UTC"
        val fixed = z as? ZoneOffset ?: z.id.takeIf { it.startsWith("GMT") || it.startsWith("UT") }?.let { z.normalized() as? ZoneOffset }
        val s = fixed?.totalSeconds ?: return z.id
        if (s == 0) return "UTC"
        if (s % 3600 == 0 && s / 3600 in -12..14) return "Etc/GMT" + (if (s > 0) "-" else "+") + kotlin.math.abs(s / 3600)
        val a = kotlin.math.abs(s)
        val hm = String.format(Locale.ROOT, "%02d%02d", a / 3600, a / 60 % 60)
        val posix = String.format(Locale.ROOT, "%02d:%02d", a / 3600, a / 60 % 60) +
            (if (a % 60 != 0) String.format(Locale.ROOT, ":%02d", a % 60) else "")
        return if (s > 0) "<+$hm>-$posix" else "<-$hm>$posix"
    }

    fun array(env: Map<String, String>): Array<String> = env.map { (key, value) ->
        require(!key.contains('=') && !key.contains('\u0000') && !value.contains('\u0000')) { "Invalid environment entry" }
        "$key=$value"
    }.toTypedArray()
}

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

/** Shared lifecycle for console processes: stdout pump, waiter, close and machine lease release. */
abstract class AppineConsoleProcess(
    protected val runtime: AppineRuntime,
    protected val driver: AppineDriver,
    protected val lease: MachineLease,
    protected val console: Int,
    protected val pid: Int,
) {
    protected val machine: Long get() = lease.machine
    protected val exit = CompletableDeferred<Int>()
    private val stdoutSink = PipedOutputStream()
    protected val stdoutInput = PipedInputStream(stdoutSink, 64 * 1024)
    protected val closed = AtomicBoolean(false)
    @Volatile protected var reader: Thread? = null
    @Volatile protected var waiter: Thread? = null

    protected fun startThreads(onExit: () -> Unit = {}) {
        reader = thread(isDaemon = true, name = "deck-appine-stdout") {
            val buffer = ByteArray(4096)
            try {
                while (true) {
                    val count = driver.read(machine, console, buffer)
                    if (count <= 0) break
                    stdoutSink.write(buffer, 0, count)
                    stdoutSink.flush()
                }
            } catch (_: Throwable) {
            } finally {
                runCatching { stdoutSink.close() }
            }
        }
        waiter = thread(isDaemon = true, name = "deck-appine-waiter") {
            val code = runCatching { driver.waitFor(machine, pid) }.getOrDefault(-1)
            exit.complete(code)
            onExit()
            lease.release()
        }
    }

    fun awaitExitValue(): Int {
        while (!exit.isCompleted) {
            runCatching { Thread.sleep(20) }
        }
        return exit.getCompleted()
    }

    protected fun closeConsole() {
        if (closed.compareAndSet(false, true)) {
            runCatching { driver.closeConsole(machine, console) }
            runCatching { stdoutSink.close() }
            thread(isDaemon = true, name = "deck-appine-release") {
                var waited = 0
                while (!exit.isCompleted && waited < 2_000) {
                    runCatching { Thread.sleep(50) }
                    waited += 50
                }
                lease.release()
            }
        }
    }
}

class AppineShell(
    runtime: AppineRuntime,
    driver: AppineDriver,
    lease: MachineLease,
    console: Int,
    pid: Int,
    private val rows: Int,
    private val cols: Int,
) : AppineConsoleProcess(runtime, driver, lease, console, pid), SandboxShell {
    private val _revoked = MutableStateFlow(false)
    override val revoked: StateFlow<Boolean> = _revoked.asStateFlow()
    override val exited: Deferred<Int> get() = exit

    override val input: OutputStream = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (closed.get()) throw IOException("terminal is closed")
            runtime.writeAll(machine, console, b.copyOfRange(off, off + len))
        }
        override fun close() = Unit
    }
    override val output: InputStream get() = stdoutInput

    fun begin() {
        startThreads()
    }

    fun markRevoked() {
        _revoked.value = true
        close()
    }

    override fun resize(cols: Int, rows: Int) {
        if (cols !in 1..1000 || rows !in 1..1000) return
        if (closed.get()) return
        runCatching { driver.resize(machine, console, rows, cols) }
    }

    override fun close() = closeConsole()
}

class AppineProcess(
    runtime: AppineRuntime,
    driver: AppineDriver,
    private val store: File,
    lease: MachineLease,
    console: Int,
    pid: Int,
    private val errPath: String,
) : AppineConsoleProcess(runtime, driver, lease, console, pid), SandboxProcess {
    private val stderrSink = PipedOutputStream()
    private val stderrInput = PipedInputStream(stderrSink, 64 * 1024)
    private val subjectDone = AtomicBoolean(false)
    private val stderrFailures = AtomicLong(0)
    private var errReader: Thread? = null

    override val stdin: OutputStream = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (closed.get()) throw IOException("process is closed")
            runtime.writeAll(machine, console, b.copyOfRange(off, off + len))
        }
        override fun close() = Unit
    }
    override val stdout: InputStream get() = stdoutInput
    override val stderr: InputStream get() = stderrInput

    fun begin() {
        startThreads(onExit = { subjectDone.set(true) })
        errReader = thread(isDaemon = true, name = "deck-appine-stderr") {
            var offset = 0
            try {
                while (true) {
                    val bytes = try {
                        runtime.readFile(store, errPath)
                    } catch (_: IOException) {
                        stderrFailures.incrementAndGet()
                        null
                    }
                    if (bytes != null && bytes.size > offset) {
                        stderrSink.write(bytes, offset, bytes.size - offset)
                        stderrSink.flush()
                        offset = bytes.size
                    }
                    if (subjectDone.get()) {
                        val last = try { runtime.readFile(store, errPath) } catch (_: IOException) { null }
                        if (last != null && last.size > offset) {
                            stderrSink.write(last, offset, last.size - offset)
                            stderrSink.flush()
                        }
                        break
                    }
                    Thread.sleep(50)
                }
            } catch (_: Throwable) {
            } finally {
                runCatching { stderrSink.close() }
            }
        }
    }

    /** Non-zero means one or more stderr polls failed; exposed for diagnostics, not hidden. */
    fun stderrReadFailures(): Long = stderrFailures.get()

    override fun isAlive(): Boolean = !exit.isCompleted
    override fun awaitExit(): Int = awaitExitValue()

    override fun close() {
        closeConsole()
        runCatching { errReader?.join(1_500) }
        runCatching { stderrSink.close() }
    }
}
