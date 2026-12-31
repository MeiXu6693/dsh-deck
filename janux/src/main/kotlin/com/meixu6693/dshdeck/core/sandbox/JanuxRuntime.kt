package com.meixu6693.dshdeck.core.sandbox

import com.meixu6693.dshdeck.core.cap.sandbox.RootfsExtractor
import com.meixu6693.dshdeck.core.workspace.SandboxError
import com.meixu6693.dshdeck.core.workspace.WorkspaceFileGate
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** A truncated, duplicated or ambiguous listing must never authorize writeback. */
internal fun parseJanuxListing(result: GuestCommandOutcome): StoreListing {
    if (result.exitCode != 0 || result.timedOut || result.droppedBytes != 0L) {
        throw IOException("Incomplete workspace listing (exit ${result.exitCode})")
    }
    val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(result.output)).toString()
    val header = "ENTRIES\u0000"
    val footer = "END\u0000"
    if (!text.startsWith(header) || !text.endsWith(footer)) throw IOException("Malformed workspace listing")
    val seen = HashSet<String>()
    val regular = ArrayList<String>()
    val other = ArrayList<String>()
    var start = header.length
    val end = text.length - footer.length
    while (start < end) {
        val stop = text.indexOf('\u0000', start)
        if (stop >= end || stop - start < 4 || !text.startsWith("./", start + 1)) {
            throw IOException("Invalid workspace entry")
        }
        val path = WorkspacePaths.normalize(text.substring(start + 3, stop))
        if (!seen.add(path)) throw IOException("Duplicate workspace entry")
        if (text[start] == 'f') regular.add(path) else other.add(path)
        start = stop + 1
    }
    return StoreListing(regular, other, confirmsDeletion = false)
}

/** Janux is an executable. The Android package owns both the executable and the private store. */
class JanuxRuntime(
    private val executable: File,
    private val live: File,
    private val files: WorkspaceFileGate,
    private val bundledBwrap: () -> ByteArray? = { null },
) : GuestRuntime, GuestWorkspaceFiles {
    private val staged = File(live.parentFile, live.name + ".new")
    private val children = mutableSetOf<Child>()
    @Volatile private var checkedDefaults = false

    override fun isolated() = JanuxRuntime(executable, live, files, bundledBwrap)

    override suspend fun ensureWorkspaceDirectory(store: File, path: String) = withContext(Dispatchers.IO) {
        checkStore(store)
        require(store == live && (path == "/workspace" || path.startsWith("/workspace/")))
        // Before any process-specific binds, /workspace is part of the private rootfs.
        files.mkdirs(store, WorkspacePaths.normalize(path.drop(1)))
    }

    override fun writeVerifiedArchive(store: File, path: String, archive: File, bytes: Long, sha256: String) {
        checkStore(store)
        require(store == staged && archive.parentFile == live.parentFile && bytes in 1..(64L shl 20))
        require(path.substringBeforeLast('/') == "/tmp/deck-cache/nar")
        val target = WorkspacePaths.normalize(path.drop(1))
        try {
            files.openRead(archive.parentFile!!, archive.name).use { source ->
                if (source.size != bytes) throw ArchiveMismatchException()
                val digest = MessageDigest.getInstance("SHA-256")
                files.replaceFrom(store, target, mode = 420, preserveLinks = true) { output ->
                    val input = DigestInputStream(source.input(), digest)
                    val buffer = ByteArray(64 * 1024)
                    var remaining = bytes
                    while (remaining > 0) {
                        val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                        if (count <= 0) throw ArchiveMismatchException()
                        output.write(buffer, 0, count)
                        remaining -= count
                    }
                    if (input.read() != -1 || source.currentSize() != bytes ||
                        digest.digest().joinToString("") { "%02x".format(it) } != sha256
                    ) throw ArchiveMismatchException()
                }
            }
        } catch (e: SandboxError) {
            throw IOException("Cannot stage Janux archive", e)
        }
    }

    override suspend fun listStore(store: File, root: String): StoreListing {
        // Janux ships GNU findutils. Emit a type and a NUL-terminated path in one traversal.
        val script = "set -e; cd \"\$1\"; printf 'ENTRIES\\000'; " +
            "find . -xdev ! -type d -printf '%y%p\\0'; printf 'END\\000'"
        val result = run(store, listOf("/bin/sh", "-c", script, "sh", root), "/",
            GuestEnvironment.base(network = false), timeoutMs = 30_000, outputLimit = 8 shl 20)
        return parseJanuxListing(result)
    }

    private fun checkStore(store: File) {
        require(store == live || store == staged) { "Unexpected Janux store" }
        if (!Files.isDirectory(store.parentFile!!.toPath(), NOFOLLOW_LINKS) ||
            !Files.isDirectory(store.toPath(), NOFOLLOW_LINKS)) throw IOException("Missing Janux store")
    }

    override fun readFile(store: File, path: String): ByteArray? = readData(store, path, 128L shl 20)?.bytes

    override fun readWorkspaceFile(store: File, path: String): WorkspaceData? {
        require(store == live && path.startsWith("/workspace/"))
        return readData(store, path, LocalWorkspaceBackend.MAX_FILE_BYTES)
    }

    private fun readData(store: File, path: String, limit: Long): WorkspaceData? {
        checkStore(store)
        require(path.startsWith('/'))
        try {
            files.openRead(store, path.drop(1)).use {
                val size = it.size
                if (size !in 0L..limit) throw IOException("Guest file exceeds read limit")
                val data = it.read(0, size.toInt())
                if (data.size.toLong() != size || it.currentSize() != size) throw IOException("Incomplete guest file")
                return WorkspaceData(data, it.stat.mode and EXECUTE_BITS)
            }
        } catch (e: SandboxError) {
            if (e.code == WorkspaceFileGate.FILE_NOT_FOUND) return null
            throw IOException("Guest read failed", e)
        }
    }

    /** Keep the original guest bytes in the same directory before importing a conflicting host edit. */
    override fun preserveConflict(store: File, path: String, data: WorkspaceData) {
        checkStore(store)
        require(store == live && path.startsWith("/workspace/"))
        val rel = WorkspacePaths.normalize(path.drop(1))
        val name = rel.substringAfterLast('/').take(60).dropLastWhile { it.isHighSurrogate() }
        val copy = WorkspacePaths.join(rel.substringBeforeLast('/'), "$name.deck-recovered-${java.util.UUID.randomUUID()}")
        WorkspacePaths.normalize(copy)
        files.createNew(store, copy).use { target ->
            try {
                target.write(data.bytes)
                target.setExecuteBits(data.executeBits, privateFile = true)
                target.channel().force(true)
            } catch (failure: Exception) {
                runCatching { target.delete() }
                throw failure
            }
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
        // --try-cwd falls back to /. A workspace command must fail if its directory is gone.
        val script = "cd \"\$1\" || exit 125; shift; exec \"\$@\""
        val seconds = if (timeoutMs > 0) ((timeoutMs - 1) / 1000 + 1).toString() else "0"
        // A zero deadline keeps GNU timeout's process group and TERM forwarding for long-lived hosts.
        val args = buildList {
            add(executable.absolutePath)
            // Janux 0.7.1 defaults to the caller's UID. Keep the guest's virtual root account.
            add("--fake-root")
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
        // Existing stores skip installation. Cover commands and long-running hosts at the same entry.
        if (store == live && !checkedDefaults) {
            val nixReady = JanuxNixConfig.upgradeLegacy(store, files)
            val bwrapReady = upgradeLegacyBwrap(store, files, bundledBwrap)
            checkedDefaults = nixReady && bwrapReady
        }
        return ProcessBuilder(args).directory(store).apply {
            environment().apply {
                // Janux now forwards its environment verbatim. Preserve the old guest defaults
                // and keep Android paths and host Nix settings out of the initial process.
                clear()
                put("HOME", "/root")
                put("PATH", GuestEnvironment.PATH)
                put("TMPDIR", "/tmp")
                put("USER", "root")
                put("TERM", "xterm-256color")
                for ((name, value) in env) {
                    if (name.startsWith("ANDROID_") || name.startsWith("NIX_")) continue
                    when (name) {
                        "TEMP", "TMP", "BOOTCLASSPATH", "DEX2OATBOOTCLASSPATH",
                        "SYSTEMSERVERCLASSPATH", "STANDALONE_SYSTEMSERVER_JARS" -> continue
                        else -> put(name, value)
                    }
                }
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
        onStarted: () -> Unit, outputLimit: Int, onProgress: ((String) -> Unit)?,
    ): GuestCommandOutcome = withContext(Dispatchers.IO) {
        require(outputLimit >= 0)
        val builder = command(store, argv, cwd, env, timeoutMs)
        start(builder.redirectErrorStream(true)).use { child ->
            onStarted()
            collect(child, timeoutMs, outputLimit, onProgress)
        }
    }

    private suspend fun collect(
        child: Child, timeoutMs: Long, limit: Int, progress: ((String) -> Unit)?,
    ): GuestCommandOutcome {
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
        if (code == null) {
            Child.stop(listOf(child))
            try {
                withTimeoutOrNull(500) { drained.await() }
            } catch (_: IOException) {
                // Process.destroy may close the pipe. Preserve all bytes delivered before then.
            }
        } else if (withTimeoutOrNull(2_000) { drained.await() } == null) {
            throw IOException("Incomplete Janux output")
        }
        val duration = (System.nanoTime() - began) / 1_000_000
        val (bytes, dropped) = output.snapshot()
        val expired = code == null || (timeoutMs > 0 && code == 124 && duration >= timeoutMs - 100)
        return GuestCommandOutcome(code ?: 124, bytes, dropped, expired, duration)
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
        val batch = synchronized(children) { children.toList() }
        try {
            Child.stop(batch)
        } finally {
            batch.forEach { it.closeStreams() }
        }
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
        private val stopping = AtomicBoolean()
        private val closed = AtomicBoolean()

        override fun close() {
            try {
                stop(listOf(this))
            } finally {
                closeStreams()
            }
        }

        fun closeStreams() {
            if (!closed.compareAndSet(false, true)) return
            runCatching { stdin.close() }
            runCatching { stdout.close() }
            runCatching { stderr.close() }
        }

        private fun waitUntil(deadline: Long) {
            val remaining = deadline - System.nanoTime()
            if (remaining > 0 && process.isAlive) process.waitFor(remaining, TimeUnit.NANOSECONDS)
        }

        companion object {
            /** Give every process group its TERM grace period concurrently. */
            fun stop(batch: List<Child>) {
                val live = batch.filter { it.process.isAlive && it.stopping.compareAndSet(false, true) }
                if (live.isEmpty()) return
                live.forEach { it.process.destroy() }
                try {
                    val graceful = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(2500)
                    live.forEach { it.waitUntil(graceful) }
                    val remaining = live.filter { it.process.isAlive }
                    remaining.forEach { it.process.destroyForcibly() }
                    val forced = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500)
                    remaining.forEach { it.waitUntil(forced) }
                } catch (_: InterruptedException) {
                    live.filter { it.process.isAlive }.forEach { it.process.destroyForcibly() }
                    Thread.currentThread().interrupt()
                }
            }
        }
    }
}
