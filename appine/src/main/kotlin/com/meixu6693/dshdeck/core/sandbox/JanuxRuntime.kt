package com.meixu6693.dshdeck.core.sandbox

import com.meixu6693.dshdeck.core.cap.sandbox.RootfsExtractor
import com.meixu6693.dshdeck.core.workspace.SandboxError
import com.meixu6693.dshdeck.core.workspace.WorkspaceFileGate
import com.meixu6693.dshdeck.core.net.DownloadMirror
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Janux is an executable. The Android package owns both the executable and the private store. */
class JanuxRuntime(
    private val executable: File,
    private val live: File,
    private val files: WorkspaceFileGate,
) : GuestRuntime {
    override val capabilities = GuestCapabilities(directoryBinds = true)
    private val staged = File(live.parentFile, live.name + ".new")
    private val children = mutableSetOf<Child>()

    override fun isolated() = JanuxRuntime(executable, live, files)

    private fun checkStore(store: File) {
        require(store == live || store == staged) { "Unexpected Janux store" }
        if (!Files.isDirectory(store.parentFile!!.toPath(), NOFOLLOW_LINKS) ||
            !Files.isDirectory(store.toPath(), NOFOLLOW_LINKS)) throw IOException("Missing Janux store")
    }

    override fun readFile(store: File, path: String): ByteArray? {
        checkStore(store)
        require(path.startsWith('/'))
        try {
            files.openRead(store, path.drop(1)).use {
                val size = it.size
                if (size !in 0L..(128L shl 20)) throw IOException("Guest file exceeds read limit")
                val data = it.read(0, size.toInt())
                if (data.size.toLong() != size || it.currentSize() != size) throw IOException("Incomplete guest file")
                return data
            }
        } catch (e: SandboxError) {
            if (e.code == WorkspaceFileGate.FILE_NOT_FOUND) return null
            throw IOException("Guest read failed", e)
        }
    }

    override fun writeFile(store: File, path: String, data: ByteArray, mode: Int, overwrite: Boolean) {
        checkStore(store)
        require(path.startsWith('/') && mode in 0..511)
        try {
            if (overwrite) {
                files.replace(store, path.drop(1), data, mode, preserveLinks = true)
            } else {
                require(mode == 384) { "Exclusive guest files must be private" }
                files.createNew(store, path.drop(1)).use { it.write(data) }
            }
        } catch (e: SandboxError) {
            throw IOException("Guest write failed", e)
        }
    }

    /** Only the size- and SHA-verified rootfs archive from RootfsInstaller reaches this method. */
    override fun importRootfs(store: File, archive: File) {
        checkStore(store)
        require(store == staged && store.list()?.isEmpty() == true)
        require(archive.parentFile == live.parentFile && Files.isRegularFile(archive.toPath(), NOFOLLOW_LINKS))
        // The shared extractor checks traversal and copies hard links on Android.
        val report = archive.inputStream().use { RootfsExtractor.extract(it, store) }
        if (report.skippedTotal != 0) throw IOException("Incomplete rootfs archive")
    }

    private fun command(
        store: File, argv: List<String>, cwd: String, env: Map<String, String>, timeoutMs: Long,
        directories: List<GuestDirectory> = emptyList(),
    ): ProcessBuilder {
        checkStore(store)
        require(argv.isNotEmpty() && argv.first().isNotEmpty() && argv.none { '\u0000' in it })
        require(cwd.startsWith('/') && '\u0000' !in cwd)
        GuestEnvironment.array(env)
        require(env.keys.none {
            it.startsWith("ORONIX_") || it.startsWith("JANUX_") || it.startsWith("LD_") || it.startsWith("DECK_JX_")
        }) { "Reserved Janux environment variable" }
        // Janux replaces HOME, PATH and TMPDIR. Restore only the caller's guest values after entry.
        val script = "export HOME=\"\$DECK_JX_HOME\" PATH=\"\$DECK_JX_PATH\" TMPDIR=\"\$DECK_JX_TMP\"; " +
            "unset DECK_JX_HOME DECK_JX_PATH DECK_JX_TMP; cd \"\$1\" || exit 125; shift; exec \"\$@\""
        val seconds = if (timeoutMs > 0) ((timeoutMs - 1) / 1000 + 1).toString() else "0"
        // A zero deadline keeps GNU timeout's process group and TERM forwarding for long-lived hosts.
        val args = buildList {
            add(executable.absolutePath)
            for (directory in directories) {
                val source = directory.source.path
                val target = directory.target
                require(store == live && directory.source.isDirectory)
                for (path in listOf(source, target)) {
                    require(path.startsWith('/') && ':' !in path && path.none { it.isISOControl() })
                    require(path.drop(1).split('/').none { it == "." || it == ".." || it.isEmpty() })
                }
                add("-b")
                add("$source:$target:" + if (directory.writable) "rw" else "ro")
            }
            add(store.absolutePath)
        } + listOf("/bin/sh", "-c", script, "--", cwd,
            "/usr/bin/timeout", "-k", "2", "--", seconds) + argv
        return ProcessBuilder(args).directory(store).apply {
            environment().apply {
                clear()
                putAll(env)
                // Apply to new processes in existing stores too. During staging
                // the only allowed bootstrap cache is the verified local closure.
                put("NIX_CONFIG", buildString {
                    append("experimental-features = nix-command flakes")
                    if (store == live) {
                        append("\nextra-substituters = ").append(DownloadMirror.nixExtraStores)
                        append("\nconnect-timeout = 5\nstalled-download-timeout = 20\ndownload-attempts = 3")
                    }
                })
                put("DECK_JX_HOME", env["HOME"] ?: "/root")
                put("DECK_JX_PATH", env["PATH"] ?: GuestEnvironment.PATH)
                put("DECK_JX_TMP", env["TMPDIR"] ?: "/tmp")
            }
        }
    }

    override suspend fun openProcess(
        store: File, argv: List<String>, cwd: String, env: Map<String, String>,
    ): GuestProcess = start(command(store, argv, cwd, env, 0))

    override suspend fun openWithDirectories(
        store: File, argv: List<String>, cwd: String, env: Map<String, String>, directories: List<GuestDirectory>,
    ): GuestProcess = start(command(store, argv, cwd, env, 0, directories))

    override suspend fun run(
        store: File, argv: List<String>, cwd: String, env: Map<String, String>, timeoutMs: Long,
        outputLimit: Int, onProgress: ((String) -> Unit)?,
    ): GuestCommandOutcome = withContext(Dispatchers.IO) {
        require(outputLimit >= 0)
        val builder = command(store, argv, cwd, env, timeoutMs)
        collect(start(builder.redirectErrorStream(true)), timeoutMs, outputLimit, onProgress)
    }

    private suspend fun collect(
        child: Child, timeoutMs: Long, limit: Int, progress: ((String) -> Unit)?,
    ): GuestCommandOutcome = child.use {
        val began = System.nanoTime()
        val output = BoundedOutput(limit)
        child.stdin.close()
        val drained = CompletableDeferred<Unit>()
        thread(isDaemon = true, name = "deck-janux-output") {
            try {
                collectOutput(output, progress, child.stdout::read)
                drained.complete(Unit)
            } catch (e: IOException) {
                drained.completeExceptionally(e)
            }
        }
        val code = if (timeoutMs <= 0) child.exited.await() else withTimeoutOrNull(timeoutMs) { child.exited.await() }
        if (code != null && withTimeoutOrNull(2_000) { drained.await() } == null) {
            throw IOException("Incomplete Janux output")
        }
        val duration = (System.nanoTime() - began) / 1_000_000
        val (bytes, dropped) = output.snapshot()
        val expired = code == null || (timeoutMs > 0 && code == 124 && duration >= timeoutMs - 100)
        GuestCommandOutcome(code ?: 124, bytes, dropped, expired, duration)
    }

    private fun start(builder: ProcessBuilder): Child = synchronized(children) {
        val child = Child(builder.start())
        children.add(child)
        thread(isDaemon = true, name = "deck-janux-wait") {
            val code = child.awaitExit()
            synchronized(children) { children.remove(child) }
            child.completion.complete(code)
        }
        child
    }

    override fun shutdownAll() {
        synchronized(children) { children.toList() }.forEach { it.close() }
    }

    private class Child(private val process: Process) : GuestProcess {
        val completion = CompletableDeferred<Int>()
        override val exited: Deferred<Int> get() = completion
        override val stdin = process.outputStream
        override val stdout = process.inputStream
        override val stderr = process.errorStream
        override fun isAlive() = process.isAlive
        override fun awaitExit() = process.waitFor()
        override fun markRevoked() = close()
        private val closed = AtomicBoolean()

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            if (process.isAlive) {
                process.destroy()
                if (!process.waitFor(2500, TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly()
                    process.waitFor(500, TimeUnit.MILLISECONDS)
                }
            }
            runCatching { stdin.close() }
            runCatching { stdout.close() }
            runCatching { stderr.close() }
        }
    }
}
