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
import com.meixu6693.dshdeck.cap.sandbox.DeckGuestPaths
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus
import com.meixu6693.dshdeck.cap.sandbox.SandboxDirs
import com.meixu6693.dshdeck.cap.sandbox.DeckMount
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

/**
 * Runs the native DSH `bash` tool outside PRoot under abwrap + libdeckrun.
 *
 * DSH's SDK host keeps running in PRoot and exposes a Unix socket in its
 * bind-mounted config directory. The `deck-android-sandbox` Cordis provider
 * validates `bash -c <command>` and the `deck-android-bash` executor connects
 * to this socket from the DSH process itself: PRoot terminates a tracee that
 * installs a nested spawn, so no connector child is started on device. This
 * server receives that request, resolves the trusted session cwd through
 * [HarnessHostControl], and launches the command on the Android kernel with:
 *
 *  - the project directory as the only writable bind (read-only mode uses a
 *    read-only bind and a read-only `/tmp`),
 *  - `/system`, `/apex` and a small read-only `/dev` set for the shell,
 *  - a synthetic `/proc`,
 *  - an ephemeral `/tmp` for workspace-write,
 *  - a cleared environment and `libdeckrun --net off`.
 *
 * No command, output, environment or credential is logged.
 */
internal class HarnessBashSandbox(
    private val context: Context,
    private val sandbox: AndroidSandbox,
    private val control: HarnessHostControl,
    private val socketFile: File,
    private val singleWorkspace: File?,
    /** guest 路径 → Android 路径;通用 argv 必须落在这些挂载里才能执行。 */
    private val mounts: List<DeckMount> = emptyList(),
) : Closeable {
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
            // The host connects to /opt/deck-config/sandbox.sock inside PRoot; this
            // line and the accept line below tell whether the connect ever arrived.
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
        client.soTimeout = HEADER_TIMEOUT_MS
        val header = try {
            readHeader(client.inputStream)
        } catch (_: Exception) {
            sendFrame(client, 'F', "invalid sandbox request".toByteArray())
            return
        }
        val prepared = try {
            prepare(header)
        } catch (rejected: Rejected) {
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
        val sessionId = (request["sessionId"] as? JsonPrimitive)?.contentOrNull ?: throw Rejected("missing session")
        if (!SESSION_ID.matches(sessionId)) throw Rejected("invalid session")
        val mode = (request["mode"] as? JsonPrimitive)?.contentOrNull ?: throw Rejected("missing mode")
        if (mode != "read-only" && mode != "workspace-write" && mode != "danger-full-access") {
            throw Rejected("invalid sandbox mode")
        }
        val argvJson = request["argv"] as? JsonArray ?: throw Rejected("missing command")
        if (argvJson.size == 0 || argvJson.size > MAX_ARGS) throw Rejected("invalid command")
        val raw = argvJson.map { (it as? JsonPrimitive)?.contentOrNull ?: throw Rejected("invalid command") }
        val invalid = raw.any { it.isEmpty() || it.contains('\u0000') || it.toByteArray(StandardCharsets.UTF_8).size > MAX_ARG }
        if (invalid) throw Rejected("invalid command")
        // bash -c 保持原样:在 Android 世界跑 /system/bin/sh。其它 argv 是通用执行面,
        // 必须先把 guest 路径翻成 Android 路径,翻不出来就拒绝,避免在错误的世界里执行。
        val exec: List<String>
        if (raw.size == 3 && raw[0] == "bash" && raw[1] == "-c") {
            if (raw[2].toByteArray(StandardCharsets.UTF_8).size > MAX_COMMAND) throw Rejected("command is too large")
            val bash = File(context.applicationInfo.nativeLibraryDir, "libdeckbash.so").takeIf(File::isFile)?.path ?: "/system/bin/sh"
            exec = listOf(bash, "-c", raw[2])
        } else {
            exec = DeckGuestPaths.translateArgv(raw, mounts)
                ?: throw Rejected("command path is outside the sandbox mounts")
        }

        val env = linkedMapOf<String, String>()
        val envObject = request["env"] as? JsonObject
        if (envObject != null) {
            if (envObject.size > 32) throw Rejected("too many environment entries")
            for ((key, value) in envObject) {
                val text = (value as? JsonPrimitive)?.contentOrNull ?: throw Rejected("invalid environment")
                if (!ENV_KEY.matches(key) || text.contains('\u0000') || text.toByteArray(StandardCharsets.UTF_8).size > MAX_ENV) {
                    throw Rejected("invalid environment")
                }
                env[key] = text
            }
        }

        val rawCwd = (request["cwd"] as? JsonPrimitive)?.contentOrNull ?: throw Rejected("missing working directory")
        // Direct host has no namespace: DSH passes the real workspace path. Map it back
        // onto the virtual /workspace boundary the sandbox uses, so the rest of the
        // request handling (validation, project choice, cwd) stays identical.
        val workspaceRoot = singleWorkspace?.canonicalPath
        val cwd = if (DirectHost.enabled(context) && workspaceRoot != null && (rawCwd == workspaceRoot || rawCwd.startsWith(workspaceRoot + "/"))) {
            if (rawCwd == workspaceRoot) "/workspace" else "/workspace/" + rawCwd.removePrefix(workspaceRoot + "/")
        } else rawCwd
        validateCwd(cwd)
        val requestedRoot = (request["root"] as? JsonPrimitive)?.contentOrNull

        // The persisted session cwd is the only trusted workspace selector.
        // The connector's process cwd is checked as a descendant, never used
        // to expand the boundary.
        val trusted = try {
            runBlocking { control.sessionCwd(sessionId) }
        } catch (_: Exception) {
            null
        } ?: throw Rejected("sandbox session is unavailable")
        // Direct host persists real workspace paths; the sandbox boundary below is virtual.
        val directRoot = singleWorkspace?.canonicalPath
        var trustedPath = trusted
        if (DirectHost.enabled(context) && directRoot != null) {
            trustedPath = when {
                trusted == directRoot -> "/workspace"
                trusted.startsWith(directRoot + "/") -> "/workspace/" + trusted.removePrefix(directRoot + "/")
                else -> trusted
            }
        }
        if (requestedRoot != null && requestedRoot != trusted && requestedRoot != trustedPath) {
            throw Rejected("working directory root is outside the session")
        }
        val match = SESSION_CWD.matchEntire(trustedPath) ?: throw Rejected("sandbox session workspace is invalid")
        val key = match.groupValues[1].takeIf(String::isNotEmpty)
        // A session cwd may point at a subdirectory of its project (a subagent
        // can have its own narrower cwd). The project directory, not the cwd,
        // is the bind and writable boundary.
        val boundary = when {
            singleWorkspace != null -> "/workspace"
            key != null -> "/workspace/$key"
            else -> "/workspace"
        }
        if (cwd != boundary && !cwd.startsWith("$boundary/")) throw Rejected("working directory is outside the session")
        if (cwd.contains('\u0000') || cwd.any { it < ' ' }) throw Rejected("invalid working directory")

        val work = sandbox.harnessWorkRoot().canonicalFile
        val project: File
        val virtualRoot: String
        if (singleWorkspace != null) {
            project = singleWorkspace.canonicalFile
            virtualRoot = "/workspace"
        } else {
            key ?: throw Rejected("sandbox session workspace is invalid")
            project = File(work, key).canonicalFile
            virtualRoot = "/workspace/$key"
        }
        if (!project.isDirectory) project.mkdirs()
        if (!project.isDirectory) throw Rejected("sandbox workspace is unavailable")
        val relative = cwd.removePrefix(boundary).trimStart('/')
        val workdir = if (relative.isEmpty() || File(project, relative).isDirectory) cwd else virtualRoot
        return Prepared(
            mode = mode,
            project = project,
            virtualRoot = virtualRoot,
            workdir = workdir,
            argv = exec,
            env = env,
        )
    }

    private fun validateCwd(cwd: String) {
        if (cwd == "/workspace") return
        if (!cwd.startsWith("/workspace/") || cwd.length > MAX_PATH) throw Rejected("invalid working directory")
        if (cwd.contains('\u0000') || cwd.any { it < ' ' }) throw Rejected("invalid working directory")
        val parts = cwd.removePrefix("/workspace/").split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." }) throw Rejected("invalid working directory")
    }

    private fun run(prepared: Prepared, client: LocalSocket) {
        Log.i(TAG, "sandbox request")
        if (!running.get()) {
            sendFrame(client, 'F', "sandbox backend is shutting down".toByteArray())
            return
        }
        val available = capability()
        if (!available.ok) {
            sendFrame(client, 'F', available.detail.toByteArray())
            return
        }

        val parent = File(context.cacheDir, "bash-sandbox").apply { mkdirs() }
        val state = Files.createTempDirectory(parent.toPath(), "run-").toFile()
        val emptyParent = File(state, "empty-workspace").apply { mkdirs() }
        val emptyTmp = File(state, "empty-tmp").apply { mkdirs() }
        try {
            val process = try {
                Log.i(TAG, "starting confined command")
                if (DirectHost.enabled(context)) startDirect(prepared, state) else start(prepared, state, emptyParent, emptyTmp)
            } catch (failure: Exception) {
                sendFrame(client, 'F', "sandbox runner could not start".toByteArray())
                return
            }
            processes.add(process)
            // close() snapshots `processes`; a request accepted just before
            // shutdown must not survive that snapshot.
            if (!running.get()) {
                stop(process)
                return
            }
            if (!sendFrame(client, 'R', ByteArray(0))) {
                stop(process)
                return
            }
            val stdout = pump(process.inputStream, 'O', client, process)
            val stderr = pump(process.errorStream, 'D', client, process)
            val stdin = thread(isDaemon = true, name = "deck-bash-stdin") {
                val disconnected = try {
                    pipeStdin(client.inputStream, process.outputStream)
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
            stdin.join(250)
            val frame = ByteArray(4)
            frame[0] = ((exit ushr 24) and 0xff).toByte()
            frame[1] = ((exit ushr 16) and 0xff).toByte()
            frame[2] = ((exit ushr 8) and 0xff).toByte()
            frame[3] = (exit and 0xff).toByte()
            sendFrame(client, 'X', frame)
            processes.remove(process)
        } finally {
            state.deleteRecursively()
        }
    }

    /**
     * Direct host mode has no abwrap/landlock runner: the command runs as the app
     * process itself, with the same app-uid confinement Android gives the host.
     * The workspace boundary is the session project directory we computed above.
     */
    private fun startDirect(prepared: Prepared, state: File): Process {
        val native = File(context.applicationInfo.nativeLibraryDir)
        val network = (sandbox.status() as? SandboxStatus.Ready)?.network == true
        val tools = Toolbox.environment(SandboxDirs(context), requireNotNull(socketFile.parentFile), prepared.project, network)
        val relative = prepared.workdir.removePrefix(prepared.virtualRoot).trimStart('/')
        val workdir = if (relative.isEmpty()) prepared.project else File(prepared.project, relative)
        val command = prepared.argv.first()
        // Android ProcessBuilder may search the parent process PATH for a bare argv[0].
        val executable = if ('/' in command) null else tools.getValue("PATH").split(':')
            .map { File(it, command) }.firstOrNull { it.isFile && it.canExecute() }
        val builder = ProcessBuilder(if (executable == null) prepared.argv else
            listOf(executable.path) + prepared.argv.drop(1)).redirectErrorStream(false)
        builder.directory(if (workdir.isDirectory) workdir else prepared.project)
        val env = builder.environment()
        env.clear()
        env.putAll(tools)
        env["LD_LIBRARY_PATH"] = native.path
        env["HOME"] = prepared.project.path
        env["TMPDIR"] = state.path
        env["TMP"] = state.path
        env["TEMP"] = state.path
        env["LANG"] = "C.UTF-8"
        env.putIfAbsent("SHELL", "/system/bin/sh")
        for ((key, value) in prepared.env) env[key] = value
        return builder.start()
    }

    private fun start(prepared: Prepared, state: File, emptyParent: File, emptyTmp: File): Process {
        val native = File(context.applicationInfo.nativeLibraryDir)
        val launcher = File(native, "libdeckrun.so")
        val runner = File(native, "libabwrap.so")
        val args = mutableListOf(
            launcher.path, "--timeout", MAX_TIMEOUT_SECONDS.toString(),
            "--nice", "10", "--max-procs", "128", "--max-file-mb", "512", "--",
            runner.path, "--backend", "auto", "--state-dir", state.path,
            "--log", "stderr", "--quiet", "--die-with-parent", "--new-session",
        )
        for (path in READ_ONLY_ROOTS) {
            if (File(path).exists()) args += listOf("--ro-bind", path, path)
        }
        for (path in READ_ONLY_DEVICES) {
            if (File(path).exists()) args += listOf("--ro-bind", path, path)
        }
        args += listOf("--proc", "/proc")
        if (prepared.mode == "workspace-write" || prepared.mode == "danger-full-access") {
            args += listOf("--tmpfs", "/tmp")
        } else {
            args += listOf("--ro-bind", emptyTmp.path, "/tmp")
        }
        if (prepared.mode == "danger-full-access") {
            // App-UID-visible roots. Android still enforces per-app and shared-storage
            // permissions; system partitions stay read-only through READ_ONLY_ROOTS.
            val roots = listOfNotNull(
                context.filesDir.parentFile,
                File("/storage/emulated/0"),
            ).mapNotNull { runCatching { it.canonicalFile }.getOrNull() }
                .filter { it.isDirectory }
                .distinctBy { it.path }
            for (root in roots) args += listOf("--bind", root.path, root.path)
        }
        if (prepared.virtualRoot == "/workspace") {
            args += listOf(
                if (prepared.mode != "read-only") "--bind" else "--ro-bind",
                prepared.project.path, "/workspace",
            )
        } else {
            // The parent is read-only in both modes: the project bind is the
            // only writable subtree, so `..` cannot widen workspace-write.
            args += listOf("--ro-bind", emptyParent.path, "/workspace")
            args += listOf(
                if (prepared.mode != "read-only") "--bind" else "--ro-bind",
                prepared.project.path, prepared.virtualRoot,
            )
        }
        args += listOf(
            "--chdir", prepared.workdir,
            "--clearenv",
            "--setenv", "PATH", "/system/bin",
            "--setenv", "HOME", "/tmp",
            "--setenv", "TMPDIR", "/tmp",
            "--setenv", "LANG", "C.UTF-8",
            "--setenv", "SHELL", "/system/bin/sh",
        )
        for ((key, value) in prepared.env) args += listOf("--setenv", key, value)
        args += listOf("--") + prepared.argv
        val builder = ProcessBuilder(args).redirectErrorStream(false)
        builder.directory(state)
        builder.environment().clear()
        builder.environment()["PATH"] = "/system/bin"
        builder.environment()["TMPDIR"] = state.path
        builder.environment()["LANG"] = "C.UTF-8"
        return builder.start()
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
    private fun pipeStdin(input: InputStream, output: OutputStream): Boolean {
        try {
            while (true) {
                val type = input.read()
                if (type < 0) return true
                val length = readLength(input)
                if (length < 0 || length > FRAME_CHUNK) throw IOException("invalid stdin frame")
                val payload = ByteArray(length)
                readFully(input, payload)
                if (type == 'C'.code) return false
                if (type != 'I'.code) continue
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
            val checked = probe()
            capability.set(checked)
            return checked
        }
    }

    private fun probe(): Capability {
        if (DirectHost.enabled(context)) return Capability(true, "direct")
        if (!Build.SUPPORTED_ABIS.contains("arm64-v8a")) return Capability(false, "backend unavailable: arm64-v8a is required")
        val native = File(context.applicationInfo.nativeLibraryDir)
        val launcher = File(native, "libdeckrun.so")
        val runner = File(native, "libabwrap.so")
        if (!launcher.canExecute() || !runner.canExecute()) {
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
            // Run the same argv shape as a real command and prove the two
            // properties the backend depends on: the project bind is writable
            // and a read-only bind really denies a mutation.
            val project = File(state, "probe-project").apply { mkdirs() }
            val readOnly = File(state, "probe-readonly").apply { mkdirs() }
            val functionalArgs = mutableListOf(
                runner.path, "--backend", "auto", "--state-dir", File(state, "functional").apply { mkdirs() }.path,
                "--log", "stderr", "--quiet", "--die-with-parent", "--new-session",
            )
            for (path in READ_ONLY_ROOTS) {
                if (File(path).exists()) functionalArgs += listOf("--ro-bind", path, path)
            }
            functionalArgs += listOf(
                "--ro-bind", "/dev/null", "/dev/null", "--proc", "/proc",
                "--tmpfs", "/tmp",
                "--ro-bind", readOnly.path, "/probe-readonly",
                "--bind", project.path, "/workspace",
                "--chdir", "/workspace",
                "--clearenv",
                "--setenv", "PATH", "/system/bin",
                "--", "/system/bin/sh", "-c",
                "printf ok > /workspace/probe.txt || exit 3; cat /workspace/probe.txt >/dev/null || exit 4; " +
                    "printf bad > /probe-readonly/probe.txt 2>/dev/null && exit 7; exit 0",
            )
            val functional = capture(functionalArgs, state, 20)
            Log.i(TAG, "probe functional exit=${functional.exit} output=${functional.output.take(1500)}")
            if (functional.exit != 0) {
                return Capability(false, "backend unavailable: abwrap cannot confine on this device (exit ${functional.exit})")
            }
            return Capability(true, "")
        } finally {
            state.deleteRecursively()
        }
    }

    private fun capture(argv: List<String>, state: File, seconds: Long): Captured {
        val builder = ProcessBuilder(argv).redirectErrorStream(true)
        builder.directory(state)
        builder.environment().clear()
        builder.environment()["PATH"] = "/system/bin"
        builder.environment()["TMPDIR"] = state.path
        builder.environment()["LANG"] = "C.UTF-8"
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
        val project: File,
        val virtualRoot: String,
        val workdir: String,
        val argv: List<String>,
        val env: Map<String, String>,
    )

    private class Rejected(message: String) : Exception(message)

    data class Status(val ready: Boolean, val detail: String, val listening: Boolean)

    private data class Capability(val ok: Boolean, val detail: String)
    private data class Captured(val exit: Int, val output: String)

    private companion object {
        const val TAG = "HarnessBashSandbox"
        const val MAX_ARGS = 64
        const val MAX_ARG = 4096
        const val MAX_CONCURRENT = 4
        const val MAX_HEADER = 512 * 1024
        const val MAX_COMMAND = 256 * 1024
        const val MAX_PATH = 4096
        const val MAX_ENV = 4096
        const val FRAME_CHUNK = 64 * 1024
        const val HEADER_TIMEOUT_MS = 90_000
        const val MAX_TIMEOUT_SECONDS = 3600
        const val ABWRAP_VERSION = "3.0.4"

        val SESSION_ID = Regex("^[a-zA-Z0-9_-]{1,128}$")
        val ENV_KEY = Regex("^DSH_[A-Z0-9_]{1,80}$")
        val SESSION_CWD = Regex("^/workspace(?:/([pch]-[a-zA-Z0-9_-]{1,100}))?(?:/[^\\u0000]*)?$")
        // /linkerconfig is not readable by the app sandbox on Android 17 (bind fails
        // with EACCES), and a shell only needs /system + /apex to start.
        val READ_ONLY_ROOTS = listOf("/system", "/apex")
        // /dev/full is not bindable on Android 16/17 (abwrap: Permission denied), and
        // nothing Deck runs needs it. Keep only the devices bash and node expect.
        val READ_ONLY_DEVICES = listOf("/dev/null", "/dev/zero", "/dev/random", "/dev/urandom")
    }
}
