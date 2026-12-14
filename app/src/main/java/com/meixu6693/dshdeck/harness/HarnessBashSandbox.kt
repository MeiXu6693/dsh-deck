package com.meixu6693.dshdeck.harness

import android.content.Context
import com.meixu6693.dshdeck.cap.sandbox.DirectHost
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.os.Build
import android.system.Os
import android.util.Log
import com.meixu6693.dshdeck.cap.sandbox.AndroidSandbox
import com.meixu6693.dshdeck.cap.sandbox.AlpineRunner
import com.meixu6693.dshdeck.cap.sandbox.ProcRunner
import com.meixu6693.dshdeck.cap.sandbox.ShareExporter
import com.meixu6693.dshdeck.core.cap.sandbox.RootfsExtractor
import com.meixu6693.dshdeck.core.cap.sandbox.ShareRules
import java.security.MessageDigest
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** Private host socket. Only the persisted session selects the ordinary writable root.
 * Every Bash command and interactive PTY goes through the same probed launcher. */
internal class HarnessBashSandbox(
    private val context: Context,
    private val sandbox: AndroidSandbox,
    private val sessionCwd: suspend (String) -> String?,
    private val socketFile: File,
    private val singleWorkspace: File?,
    private val sandboxKey: String,
) : Closeable {
    private val dirs = sandbox.harnessDirs()
    private val running = AtomicBoolean(false)
    private val server = AtomicReference<Listener?>(null)
    private val slots = Semaphore(MAX_CONCURRENT)
    private val processes = ConcurrentHashMap.newKeySet<Process>()
    private val capability = AtomicReference<Capability?>(null)

    fun start() {
        if (!running.compareAndSet(false, true)) return
        try {
            socketFile.parentFile?.mkdirs()
            runCatching { socketFile.delete() }
            server.set(Listener(socketFile))
            runCatching { Os.chmod(socketFile.path, 384 /* 0600 */) }
            Log.i(TAG, "confined Bash backend listening: ${socketFile.name} pathLength=${socketFile.path.length}")
            thread(isDaemon = true, name = "deck-bash-sandbox") { acceptLoop() }
        } catch (failure: Exception) {
            running.set(false)
            runCatching { server.getAndSet(null)?.close() }
            // The host stays usable for files, MCP and skills. A Bash call
            // fails closed through the provider because the socket is absent.
            Log.w(TAG, "confined Bash backend unavailable: ${failure.javaClass.simpleName}")
        }
    }

    override fun close() {
        running.set(false)
        runCatching { server.getAndSet(null)?.close() }
        for (process in processes.toList()) stop(process)
        runCatching { socketFile.delete() }
    }

    /** Live capability, evaluated once per process and cached with the probe result. */
    fun status(): Status {
        val checked = capability()
        return Status(checked.ok, checked.detail, running.get())
    }

    /** A filesystem-namespace Unix socket; LocalServerSocket(String) defaults to abstract. */
    private class Listener(path: File) : Closeable {
        private val bound = LocalSocket()
        private val listener = try {
            bound.bind(LocalSocketAddress(path.absolutePath, LocalSocketAddress.Namespace.FILESYSTEM))
            LocalServerSocket(bound.fileDescriptor)
        } catch (failure: Exception) {
            runCatching { bound.close() }
            throw failure
        }

        fun accept(): LocalSocket = listener.accept()

        override fun close() {
            // LocalServerSocket wraps the already-bound descriptor; closing the
            // LocalSocket releases it without a second close of the same fd.
            runCatching { bound.close() }
        }
    }

    private fun acceptLoop() {
        while (running.get()) {
            val client = try {
                server.get()?.accept() ?: break
            } catch (failure: Exception) {
                if (running.get()) {
                    Log.w(TAG, "confined Bash accept failed: ${failure.javaClass.simpleName}")
                    running.set(false)
                    runCatching { server.getAndSet(null)?.close() }
                    runCatching { socketFile.delete() }
                }
                break
            }
            Log.i(TAG, "confined Bash client connected")
            if (!slots.tryAcquire()) {
                runCatching { client.close() }
                continue
            }
            thread(isDaemon = true, name = "deck-bash-client") {
                try {
                    handle(client)
                } catch (failure: Exception) {
                    runCatching { sendFrame(client, 'F', "sandbox request failed".toByteArray()) }
                } finally {
                    runCatching { client.close() }
                    slots.release()
                }
            }
        }
    }

    private fun handle(client: LocalSocket) {
        if (client.peerCredentials.uid != android.os.Process.myUid()) return
        client.soTimeout = HEADER_TIMEOUT_MS
        val header = try {
            readHeader(client.inputStream)
        } catch (_: Exception) {
            sendFrame(client, 'F', "invalid sandbox request".toByteArray())
            return
        }
        val prepared = try {
            prepare(header)
        } catch (rejected: IllegalArgumentException) {
            sendFrame(client, 'F', (rejected.message ?: "invalid sandbox request").toByteArray())
            return
        }
        client.soTimeout = 0
        run(prepared, client)
    }

    private fun prepare(header: String): Prepared {
        if (header.length > MAX_HEADER) throw Rejected("request is too large")
        val request = try {
            Json.parseToJsonElement(header) as JsonObject
        } catch (_: Exception) {
            throw Rejected("invalid sandbox request")
        }
        if ((request["v"] as? JsonPrimitive)?.intOrNull != 1) throw Rejected("unsupported sandbox protocol")
        val key = (request["key"] as? JsonPrimitive)?.contentOrNull.orEmpty()
        if (sandboxKey.isEmpty() || !MessageDigest.isEqual(key.toByteArray(), sandboxKey.toByteArray())) {
            throw Rejected("Deck sandbox [host] invalid connection. Restart the local host.")
        }
        val sessionId = (request["sessionId"] as? JsonPrimitive)?.contentOrNull ?: throw Rejected("missing session")
        if (!SESSION_ID.matches(sessionId)) throw Rejected("invalid session")
        val mode = (request["mode"] as? JsonPrimitive)?.contentOrNull ?: throw Rejected("missing mode")
        if (mode != "read-only" && mode != "workspace-write" && mode != "danger-full-access") {
            throw Rejected("invalid sandbox mode")
        }
        val raw = (request["argv"] as? JsonArray).orEmpty().map {
            (it as? JsonPrimitive)?.contentOrNull ?: throw Rejected("invalid command")
        }
        val terminal = raw == listOf("/bin/bash", "--noprofile", "--norc", "-i")
        val command = raw.getOrNull(2)?.takeIf {
            raw.size == 3 && raw[0] == "bash" && raw[1] == "-c" && it.isNotEmpty() &&
                !it.contains('\u0000') && it.toByteArray().size <= MAX_COMMAND
        }
        // Any other program the host runs through this provider (the Git panel
        // spawns git, tooling spawns gh, …) runs with its own argv.
        val program = raw.takeIf {
            it.isNotEmpty() && it.size <= MAX_ARGS && it.all { arg ->
                arg.isNotEmpty() && !arg.contains('\u0000') &&
                    arg.toByteArray(StandardCharsets.UTF_8).size <= MAX_ARG
            }
        }
        val operation = (request["op"] as? JsonPrimitive)?.contentOrNull
        val writing = operation == "download"
        val checking = operation == "status"
        if (operation != null && !writing && !checking) throw Rejected("Deck sandbox [op] unsupported operation")
        if (if (writing || checking) raw.isNotEmpty() else !terminal && command == null && program == null) {
            throw Rejected("Deck sandbox [argv] invalid shell request")
        }
        val size = (request["size"] as? JsonPrimitive)?.intOrNull
        if (writing && (size == null || size !in 0..ShareRules.MAX_BYTES.toInt())) throw Rejected("Invalid download size")
        val target = (request["approvedTarget"] as? JsonPrimitive)?.contentOrNull
        val grant = SandboxGrant.resolve(dirs.work, mode, target, command, terminal)
        if (checking && grant != SandboxGrant.None) throw Rejected("Deck sandbox [status] cannot request additional permissions")
        if (writing && grant !is SandboxGrant.Download) throw Rejected("Deck sandbox [Downloads] one-shot approval required")
        fun dimension(key: String, fallback: Int) = ((request[key] as? JsonPrimitive)?.intOrNull ?: fallback).also {
            if (it !in 1..1000) throw Rejected("invalid PTY $key")
        }
        val pty = if (terminal) AlpineRunner.Terminal(dimension("cols", 80), dimension("rows", 24)) else null
        val exec = when {
            terminal -> raw
            command != null && grant !is SandboxGrant.Install -> listOf("/bin/bash", "--noprofile", "--norc", "-c", command)
            program != null && grant !is SandboxGrant.Install -> program
            else -> emptyList()
        }

        val env = linkedMapOf<String, String>()
        val envObject = request["env"] as? JsonObject
        if (envObject != null) {
            if (envObject.size > 32) throw Rejected("too many environment entries")
            for ((key, value) in envObject) {
                val text = (value as? JsonPrimitive)?.contentOrNull ?: throw Rejected("invalid environment")
                if (key !in ALLOWED_ENV || text.contains('\u0000') || text.toByteArray(StandardCharsets.UTF_8).size > MAX_ENV) {
                    throw Rejected("invalid environment")
                }
                env[key] = text
            }
        }

        val rawCwd = (request["cwd"] as? JsonPrimitive)?.contentOrNull ?: throw Rejected("missing working directory")
        val trusted = try {
            runBlocking { sessionCwd(sessionId) }
        } catch (_: Exception) {
            null
        } ?: throw Rejected("Deck sandbox [session.cwd] unavailable. Reopen the session before retrying.")
        val paths = try {
            val approvedCwd = (grant as? SandboxGrant.Directory)?.root?.takeIf { it.path == rawCwd }
            val resolved = SandboxSessionPaths.resolve(
                sandbox.harnessWorkRoot(), singleWorkspace, trusted,
                (request["root"] as? JsonPrimitive)?.contentOrNull, if (approvedCwd == null) rawCwd else trusted,
                DirectHost.enabled(context),
            )
            if (approvedCwd == null) resolved else resolved.copy(cwd = approvedCwd, chdir = approvedCwd.path)
        } catch (e: IllegalArgumentException) {
            throw Rejected(e.message ?: "Deck sandbox [workdir] invalid")
        } catch (_: IOException) {
            throw Rejected("Deck sandbox [workdir] could not resolve '$rawCwd'. Reopen the session folder.")
        }
        val term = if ((request["term"] as? JsonPrimitive)?.contentOrNull == "xterm-256color") "xterm-256color" else "dumb"
        return Prepared(mode, paths, exec, env, sessionId, pty, grant, if (writing) size else null, term, checking)
    }

    private fun run(prepared: Prepared, client: LocalSocket) {
        Log.i(TAG, "sandbox request")
        if (!running.get()) {
            sendFrame(client, 'F', "sandbox backend is shutting down".toByteArray())
            return
        }
        if (prepared.checking) {
            val status = status()
            val response = org.json.JSONObject()
                .put("network", sandbox.networkAllowed())
                .put("root", prepared.paths.mount)
                .put("ready", status.ready && status.listening)
                .put("detail", status.detail)
            sendFrame(client, 'R', ByteArray(0))
            sendFrame(client, 'O', response.toString().toByteArray())
            sendFrame(client, 'X', ByteArray(4))
            return
        }
        val parent = File(context.cacheDir, "bash-sandbox").apply { mkdirs() }
        val state = Files.createTempDirectory(parent.toPath(), "run-").toFile()
        val installing = prepared.grant is SandboxGrant.Install
        if (installing && !packageLock.tryAcquire()) {
            state.delete()
            sendFrame(client, 'F', "Deck sandbox [apk] another installation is running.".toByteArray())
            return
        }
        try {
            if (prepared.downloadSize != null) {
                acceptDownload(prepared, client, state)
                return
            }
            val available = capability()
            if (!available.ok) {
                sendFrame(client, 'F', available.detail.toByteArray())
                return
            }
            val sizeFile = prepared.terminal?.let { File(state, "pty.size") }
            val process = try {
                val network = sandbox.networkAllowed()
                if (installing && !network) throw Rejected("Deck sandbox [apk] network disabled. Enable sandbox networking in Deck.")
                builder(prepared, state, network, sizeFile).start()
            } catch (e: Rejected) {
                sendFrame(client, 'F', e.message.orEmpty().toByteArray())
                return
            } catch (_: Exception) {
                sendFrame(client, 'F', "Deck sandbox [launcher] failed to start in '${prepared.paths.chdir}'. Check the Alpine runtime.".toByteArray())
                return
            }
            processes.add(process)
            // close() snapshots `processes`; a request accepted just before
            // shutdown must not survive that snapshot.
            if (!running.get()) {
                stop(process)
                return
            }
            val ready = if (prepared.terminal == null) ByteArray(0) else try {
                terminalPid(process).toString().toByteArray()
            } catch (_: Exception) {
                stop(process)
                sendFrame(client, 'F', "Deck sandbox [PTY] failed to open the interactive shell.".toByteArray())
                return
            }
            if (!sendFrame(client, 'R', ready)) {
                stop(process)
                return
            }
            val stdout = pump(process.inputStream, 'O', client, process)
            val stderr = pump(process.errorStream, 'D', client, process)
            thread(isDaemon = true, name = "deck-bash-stdin") {
                val disconnected = try {
                    pipeStdin(client.inputStream, process.outputStream, sizeFile)
                } catch (_: Exception) {
                    true
                }
                // Client EOF is cancellation: a connector killed by DSH closes
                // the socket without an exit frame. Stop the whole tree now.
                if (disconnected) {
                    stop(process)
                } else {
                    // A normal stdin close is the `C` frame, not the end of the
                    // connection: keep watching for the client's FIN so a cancel
                    // after the command started still tears down the tree.
                    val canceled = try {
                        val scratch = ByteArray(256)
                        while (client.inputStream.read(scratch) >= 0) Unit
                        true
                    } catch (_: Exception) {
                        true
                    }
                    if (canceled) stop(process)
                }
            }
            val exit = try {
                process.waitFor()
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                stop(process)
                -1
            }
            runCatching { process.outputStream.close() }
            stdout.join(1_000)
            stderr.join(1_000)
            processes.remove(process)
            if (exit == 0 && prepared.grant is SandboxGrant.Download) {
                val name = prepared.grant.name
                val stage = File(state, "download")
                if (stage.list()?.toList() != listOf(name)) {
                    sendFrame(client, 'F', "Deck sandbox [Downloads] expected only '${SandboxGrant.DOWNLOAD}$name'. No file was exported.".toByteArray())
                    return
                }
                val actual = publish(stage, name)
                sendFrame(client, 'O', "Saved $actual\n".toByteArray())
            }
            val frame = ByteArray(4)
            frame[0] = ((exit ushr 24) and 0xff).toByte()
            frame[1] = ((exit ushr 16) and 0xff).toByte()
            frame[2] = ((exit ushr 8) and 0xff).toByte()
            frame[3] = (exit and 0xff).toByte()
            sendFrame(client, 'X', frame)
        } finally {
            if (installing) packageLock.release()
            RootfsExtractor.deleteTree(state)
        }
    }

    private fun acceptDownload(prepared: Prepared, client: LocalSocket, state: File) {
        val grant = prepared.grant as SandboxGrant.Download
        var remaining = checkNotNull(prepared.downloadSize)
        client.soTimeout = HEADER_TIMEOUT_MS
        if (!sendFrame(client, 'R', ByteArray(0))) return
        File(state, grant.name).outputStream().use { output ->
            val chunk = ByteArray(FRAME_CHUNK)
            while (true) {
                val type = client.inputStream.read()
                if (type < 0) return
                val size = readLength(client.inputStream)
                if (type == 'C'.code && remaining == 0 && size == 0) break
                if (type != 'I'.code || size !in 1..minOf(FRAME_CHUNK, remaining)) throw IOException("invalid download frame")
                java.io.DataInputStream(client.inputStream).readFully(chunk, 0, size)
                output.write(chunk, 0, size)
                remaining -= size
            }
        }
        if (!running.get()) return
        val actual = publish(state, grant.name)
        sendFrame(client, 'O', actual.toByteArray())
        sendFrame(client, 'X', ByteArray(4))
    }

    private fun publish(directory: File, name: String): String {
        val saved = sandbox.files.openRead(directory, name).use { file ->
            require(file.size <= ShareRules.MAX_BYTES)
            runBlocking { ShareExporter(context).download(file.input(), name) }
        }
        return "/sdcard/${saved.savedAs}"
    }

    private fun builder(prepared: Prepared, state: File, network: Boolean, sizeFile: File? = null): ProcessBuilder {
        val readOnly = prepared.mode == "read-only"
        val packages = (prepared.grant as? SandboxGrant.Install)?.packages.orEmpty()
        val terminal = prepared.terminal?.copy(sizeFile = sizeFile, reportPid = true)
        // One credential directory for every gh/glab caller: the terminal logs in,
        // this bash and the host-spawned forge plugins read the same files.
        val auth = dirs.gh.apply { mkdirs() }
        val binds = buildList {
            val resolv = File(state, "resolv.conf")
            resolv.writeText(if (network) sandbox.harnessDns().joinToString("") { "nameserver $it\n" } else "")
            add(AlpineRunner.Bind(resolv, "/etc/resolv.conf"))
            if (packages.isEmpty()) {
                add(AlpineRunner.Bind(prepared.paths.root, prepared.paths.mount, !readOnly))
                // Only the interactive terminal may write credentials.
                add(AlpineRunner.Bind(auth, "/deck/gh", terminal != null && !readOnly))
            }
            when (val grant = prepared.grant) {
                is SandboxGrant.Directory -> if (grant.root != prepared.paths.root) {
                    add(AlpineRunner.Bind(grant.root, grant.root.path, true))
                }
                is SandboxGrant.Download -> {
                    val stage = File(state, "download").apply { check(mkdir()) }
                    add(AlpineRunner.Bind(stage, SandboxGrant.DOWNLOAD.dropLast(1), true))
                }
                is SandboxGrant.Install -> {
                    val release = File(dirs.rootfs, "etc/alpine-release").readText().trim().substringBeforeLast('.')
                    check(Regex("""\d+\.\d+""").matches(release))
                    val repos = File(state, "repositories")
                    repos.writeText(listOf("main", "community").joinToString("") { "https://dl-cdn.alpinelinux.org/alpine/v$release/$it\n" })
                    add(AlpineRunner.Bind(repos, "/deck/repositories"))
                }
                SandboxGrant.None -> Unit
            }
        }
        val args = AlpineRunner.argv(dirs, state, prepared.paths.chdir, prepared.argv, binds, network,
            if (terminal != null) 0 else MAX_TIMEOUT_SECONDS, readOnly, terminal, packages)
        return ProcessBuilder(args).directory(state).apply {
            environment().apply {
                clear()
                putAll(AlpineRunner.environment(dirs))
                if (network) {
                    val proxy = sandbox.harnessProxy()
                    if (proxy.isNotBlank()) {
                        for (key in listOf("http_proxy", "https_proxy", "all_proxy")) {
                            put(key, proxy)
                            put(key.uppercase(), proxy)
                        }
                        put("NO_PROXY", ProcRunner.NO_PROXY)
                        put("no_proxy", ProcRunner.NO_PROXY)
                    }
                }
                if (packages.isEmpty()) {
                    put("GH_CONFIG_DIR", "/deck/gh")
                    // gh auth setup-git writes the credential helper here as well, so a
                    // login also enables plain `git push` from the same secret.
                    put("GIT_CONFIG_GLOBAL", "/deck/gh/gitconfig")
                    putAll(prepared.env)
                    if (terminal != null) {
                        put("TERM", prepared.term)
                        put("PAGER", "cat")
                        put("GIT_PAGER", "cat")
                        put("PS1", "dsh> ")
                        put("PROMPT_COMMAND", "printf '\\033]133;D;%s\\007' \"\$?\"; PS1='dsh> '")
                    }
                }
            }
        }
    }

    private fun terminalPid(process: Process): Int {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        val stream = process.inputStream
        val info = ByteArrayOutputStream()
        while (System.nanoTime() < deadline && info.size() < 8192) {
            if (stream.available() == 0) {
                check(process.isAlive)
                Thread.sleep(5)
                continue
            }
            val byte = stream.read()
            if (byte < 0) break
            if (byte == '\n'.code) {
                val json = Json.parseToJsonElement(info.toString("UTF-8").trim()) as JsonObject
                return checkNotNull((json["child-pid"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 1 })
            }
            info.write(byte)
        }
        throw IOException("PTY startup timed out")
    }

    private fun pump(input: InputStream, type: Char, client: LocalSocket, process: Process): Thread =
        thread(isDaemon = true, name = "deck-bash-output") {
            val buffer = ByteArray(FRAME_CHUNK)
            try {
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (count == 0) continue
                    if (!sendFrame(client, type, buffer.copyOf(count))) {
                        stop(process)
                        break
                    }
                }
            } catch (_: Exception) {
                stop(process)
            }
        }

    /** @return true when the client socket ended instead of a normal stdin C frame. */
    private fun pipeStdin(input: InputStream, output: OutputStream, sizeFile: File?): Boolean {
        try {
            while (true) {
                val type = input.read()
                if (type < 0) return true
                val length = readLength(input)
                if (length < 0 || length > FRAME_CHUNK) throw IOException("invalid stdin frame")
                val payload = ByteArray(length)
                readFully(input, payload)
                if (type == 'C'.code) return false
                if (type == 'T'.code) return true
                if (type == 'W'.code && sizeFile != null && length == 8) {
                    val size = java.nio.ByteBuffer.wrap(payload)
                    val cols = size.int
                    val rows = size.int
                    if (cols in 1..1000 && rows in 1..1000) sizeFile.writeText("$cols $rows")
                    continue
                }
                if (type != 'I'.code) throw IOException("invalid stdin frame")
                output.write(payload)
                output.flush()
            }
        } finally {
            runCatching { output.close() }
        }
    }

    private fun readHeader(input: InputStream): String {
        val out = ByteArrayOutputStream()
        while (true) {
            val byte = input.read()
            if (byte < 0) throw IOException("connection closed")
            if (byte == '\n'.code) break
            if (out.size() >= MAX_HEADER) throw IOException("request is too large")
            out.write(byte)
        }
        return out.toString(StandardCharsets.UTF_8.name())
    }

    private fun readLength(input: InputStream): Int {
        val header = ByteArray(4)
        readFully(input, header)
        return ((header[0].toInt() and 0xff) shl 24) or
            ((header[1].toInt() and 0xff) shl 16) or
            ((header[2].toInt() and 0xff) shl 8) or
            (header[3].toInt() and 0xff)
    }

    private fun readFully(input: InputStream, buffer: ByteArray) {
        var offset = 0
        while (offset < buffer.size) {
            val count = input.read(buffer, offset, buffer.size - offset)
            if (count < 0) throw IOException("connection closed")
            offset += count
        }
    }

    private fun sendFrame(client: LocalSocket, type: Char, payload: ByteArray): Boolean = synchronized(client) {
        try {
            val out = client.outputStream
            out.write(type.code)
            out.write((payload.size ushr 24) and 0xff)
            out.write((payload.size ushr 16) and 0xff)
            out.write((payload.size ushr 8) and 0xff)
            out.write(payload.size and 0xff)
            out.write(payload)
            out.flush()
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun stop(process: Process) {
        processes.remove(process)
        runCatching { process.destroy() }
        // libdeckrun gives descendants a 2 s SIGTERM grace and then spends up
        // to ~10 s walking and SIGKILLing the tree. Killing the supervisor at
        // the 2 s boundary would abandon exactly that cleanup, so wait for the
        // full budget before the last-resort kill.
        if (runCatching { process.waitFor(14, TimeUnit.SECONDS) }.getOrDefault(false)) return
        runCatching { process.destroyForcibly() }
    }

    private fun capability(): Capability {
        capability.get()?.let { return it }
        synchronized(capability) {
            capability.get()?.let { return it }
            val checked = try { probe() } catch (_: Exception) {
                Capability(false, "Deck sandbox [probe] Alpine runner unavailable. Check the installed runtime.")
            }
            capability.set(checked)
            return checked
        }
    }

    private fun probe(): Capability {
        if (!Build.SUPPORTED_ABIS.contains("arm64-v8a")) return Capability(false, "backend unavailable: arm64-v8a is required")
        val native = File(context.applicationInfo.nativeLibraryDir)
        val launcher = File(native, "libdeckrun.so")
        val runner = File(native, "libabwrap.so")
        if (!launcher.canExecute() || !runner.canExecute() || !dirs.lib("libdeckmusl.so").canExecute()) {
            return Capability(false, "backend unavailable: the sandbox runners are missing")
        }
        val state = Files.createTempDirectory(File(context.cacheDir, "bash-sandbox").apply { mkdirs() }.toPath(), "probe-").toFile()
        try {
            Log.i(TAG, "probe deckrun")
            val self = capture(listOf(launcher.path, "--self-test"), state, 15)
            val lines = self.output.lineSequence().map(String::trim).toList()
            if (self.exit != 0 || "deckrun ok" !in lines || lines.none { it.startsWith("seccomp ok") }) {
                return Capability(false, "backend unavailable: network isolation is not available")
            }
            val version = capture(listOf(runner.path, "--version"), state, 10)
            if (version.exit != 0 || version.output.lineSequence().map(String::trim)
                    .none { it == "abwrap $ABWRAP_VERSION" }) {
                return Capability(false, "backend unavailable: abwrap $ABWRAP_VERSION is required")
            }
            val project = File(state, "project").apply { mkdirs() }.canonicalFile
            val paths = SandboxSessionPaths(project, project, project.path, project.path)
            val marker = File(project, "probe")
            fun checkMode(mode: String, command: String): Boolean {
                val request = Prepared(mode, paths, listOf("/bin/bash", "--norc", "-c", command), emptyMap())
                return capture(builder(request, state, false), 15).exit == 0
            }
            if (!checkMode("workspace-write", "printf ok > probe && cat probe >/dev/null") ||
                !marker.isFile || marker.readText() != "ok" ||
                !checkMode("read-only", "cat probe >/dev/null && ! printf bad > probe") || marker.readText() != "ok"
            ) return Capability(false, "Deck sandbox [probe] cannot verify Alpine workspace protection. No command was run.")
            val abi = AlpineRunner.landlockAbi(dirs)
            val fs = if (abi >= 3) "Landlock ABI $abi" else "abwrap path mediation, no Landlock"
            return Capability(true, "partial · $fs · seccomp · PTY ${if ("pty ok" in lines) "ready" else "unavailable"}")
        } finally {
            RootfsExtractor.deleteTree(state)
        }
    }

    private fun capture(argv: List<String>, state: File, seconds: Long): Captured =
        capture(ProcessBuilder(argv).directory(state).apply { environment().clear() }, seconds)

    private fun capture(builder: ProcessBuilder, seconds: Long): Captured {
        builder.redirectErrorStream(true)
        val process = builder.start()
        runCatching { process.outputStream.close() }
        val output = ByteArrayOutputStream()
        val reader = thread(isDaemon = true) {
            runCatching { process.inputStream.use { it.copyTo(output) } }
        }
        val finished = process.waitFor(seconds, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            reader.join(500)
            return Captured(-1, "")
        }
        reader.join(500)
        return Captured(process.exitValue(), output.toString(StandardCharsets.UTF_8.name()))
    }

    private data class Prepared(
        val mode: String,
        val paths: SandboxSessionPaths,
        val argv: List<String>,
        val env: Map<String, String>,
        val sessionId: String? = null,
        val terminal: AlpineRunner.Terminal? = null,
        val grant: SandboxGrant = SandboxGrant.None,
        val downloadSize: Int? = null,
        val term: String = "dumb",
        val checking: Boolean = false,
    )

    private class Rejected(message: String) : IllegalArgumentException(message)

    data class Status(val ready: Boolean, val detail: String, val listening: Boolean)

    private data class Capability(val ok: Boolean, val detail: String)
    private data class Captured(val exit: Int, val output: String)

    private companion object {
        const val TAG = "HarnessBashSandbox"
        val packageLock = Semaphore(1)
        const val MAX_CONCURRENT = 4
        const val MAX_HEADER = 512 * 1024
        const val MAX_COMMAND = 256 * 1024
        /** 非 bash 程序的 argv 上限:单个参数与总个数。 */
        const val MAX_ARG = 32 * 1024
        const val MAX_ARGS = 512
        const val MAX_ENV = 4096
        const val FRAME_CHUNK = 64 * 1024
        const val HEADER_TIMEOUT_MS = 90_000
        const val MAX_TIMEOUT_SECONDS = 3600
        const val ABWRAP_VERSION = "3.0.4"

        val SESSION_ID = Regex("^[a-zA-Z0-9_-]{1,128}$")
        val ALLOWED_ENV = setOf(
            "DSH_SHELL", "DSH_SESSION_ID", "DSH_PTY_SESSION_ID", "DSH_PROFILE",
            "GH_TOKEN", "GITHUB_TOKEN", "GLAB_TOKEN", "GITLAB_TOKEN",
        )
    }
}
