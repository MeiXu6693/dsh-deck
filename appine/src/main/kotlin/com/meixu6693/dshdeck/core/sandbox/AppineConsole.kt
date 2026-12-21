package com.meixu6693.dshdeck.core.sandbox

import com.meixu6693.dshdeck.core.cap.sandbox.SandboxProcess
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxShell
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Shared lifecycle for console processes: stdout pump, waiter, close and machine lease release. */
abstract class AppineConsoleProcess(
    protected val runtime: AppineRuntime,
    protected val driver: AppineDriver,
    protected val lease: MachineLease,
    protected val console: Int,
    protected val pid: Int,
) : Closeable {
    protected val machine: Long get() = lease.machine
    private val exit = CompletableDeferred<Int>()
    val exited: Deferred<Int> get() = exit
    private val stdoutSink = PipedOutputStream()
    protected val stdoutInput = PipedInputStream(stdoutSink, 64 * 1024)
    protected val closed = AtomicBoolean(false)
    private var waiter: Thread? = null

    protected fun startThreads() {
        thread(isDaemon = true, name = "deck-appine-stdout") {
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
            lease.release()
            exit.complete(code)
        }
    }

    open fun markRevoked() = close()

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { driver.closeConsole(machine, console) }
        runCatching { stdoutSink.close() }
        if (!exit.isCompleted) thread(isDaemon = true, name = "deck-appine-release") {
            runCatching { waiter?.join(2_000) }
            // A console close is not evidence of a successful guest exit.
            lease.release()
            exit.complete(-1)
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

    override fun markRevoked() {
        _revoked.value = true
        close()
    }

    override fun resize(cols: Int, rows: Int) {
        if (cols !in 1..1000 || rows !in 1..1000) return
        if (closed.get()) return
        runCatching { driver.resize(machine, console, rows, cols) }
    }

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
        startThreads()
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
                    if (exited.isCompleted) {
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

    override fun isAlive(): Boolean = !exited.isCompleted
    override fun awaitExit(): Int = runBlocking { exited.await() }

    override fun close() {
        super.close()
        runCatching { errReader?.join(1_500) }
        runCatching { stderrSink.close() }
    }
}
