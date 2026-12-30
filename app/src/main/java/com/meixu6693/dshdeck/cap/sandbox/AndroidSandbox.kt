package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.core.sandbox.WorkspacePaths
import com.meixu6693.dshdeck.core.sandbox.GuestSession
import com.meixu6693.dshdeck.core.sandbox.GuestRuntime
import com.meixu6693.dshdeck.core.sandbox.GuestEnvironment
import android.content.Context
import android.util.Log
import com.meixu6693.dshdeck.chat.SharedFile
import com.meixu6693.dshdeck.core.cap.sandbox.CommandResult
import com.meixu6693.dshdeck.core.workspace.GatedFile
import com.meixu6693.dshdeck.core.workspace.SandboxError
import com.meixu6693.dshdeck.core.workspace.SandboxPaths
import com.meixu6693.dshdeck.core.workspace.WorkspaceFileGate
import com.meixu6693.dshdeck.core.workspace.WorkspacePathCheck
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxPort
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxProcess
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxShell
import com.meixu6693.dshdeck.core.cap.sandbox.PhoneCommandHandler
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus
import com.meixu6693.dshdeck.core.cap.sandbox.ShareRules
import com.meixu6693.dshdeck.core.learn.knowledge.ScriptEntry
import com.meixu6693.dshdeck.core.learn.knowledge.ScriptManifest
import com.meixu6693.dshdeck.core.workspace.SandboxTree
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

private const val SIZE_CACHE_MS = 60_000L
internal val FALLBACK_DNS = listOf("1.1.1.1", "8.8.8.8")
private const val TAG = "AndroidSandbox"
internal const val SHARE_MAX_FILES = 20
internal const val SHARE_MAX_BYTES = 500L shl 20
private const val MIN_FREE_BYTES = 500L shl 20

internal class ShareQuota(private val maxFiles: Int = SHARE_MAX_FILES, private val maxBytes: Long = SHARE_MAX_BYTES) {
    private var files = 0
    private var bytes = 0L

    @Synchronized fun reserve(size: Long) {
        if (files + 1 > maxFiles || bytes + size > maxBytes) {
            throw SandboxError("share_limit", "One task can share at most $maxFiles files and ${maxBytes shr 20} MB in total.", recoverable = false)
        }
        files++
        bytes += size
    }

    @Synchronized fun settle(reserved: Long, actual: Long) { bytes += actual - reserved }
    @Synchronized fun release(reserved: Long) { files--; bytes -= reserved }
}

/** [SandboxPort] backed by the selected guest runtime. Host files stay authoritative; snapshots and writebacks go through the store file interface. */
class AndroidSandbox internal constructor(
    private val dirs: SandboxDirs,
    private val currentStatus: () -> SandboxStatus,
    private val dnsServers: () -> List<String>,
    private val bridges: Boolean = false,
    private val version: String = "",
    private val exporter: (suspend (GatedFile, String) -> SharedFile)? = null,
    private val onShared: (SharedFile) -> Unit = {},
    private val sync: suspend () -> Unit = {},
    private val skillFiles: () -> Map<String, ByteArray> = { emptyMap() },
    private val startPreparing: () -> Job? = { null },
    private val allowNetwork: (() -> Boolean)? = null,
    private val clientScript: () -> ByteArray? = { null },
    override val folderFiles: com.meixu6693.dshdeck.core.cap.sandbox.FolderFiles? = null,
    guest: GuestRuntime? = null,
    private val selectedDsh: () -> String? = { null },
    work: SandboxWorkspace? = null,
) : SandboxPort {
    // Status and host-side file lookups do not need a running Android application.
    private val guest by lazy { guest ?: SharedGuestRuntime }
    private val work by lazy { work ?: SandboxWorkspace(dirs, this.guest) }
    override val tree get() = dirs.tree

    constructor(context: Context, state: SandboxState, onShared: (SharedFile) -> Unit = {}) : this(
        SandboxDirs(context), { state.status.value }, { SandboxDns.servers(context) }, bridges = true, version = versionOf(context),
        exporter = ShareExporter(context)::export, onShared = onShared, sync = { SkillsSync.sync(SandboxDirs(context)) { state.status.value is SandboxStatus.Ready } },
        skillFiles = { SkillsSync.bundled },
        startPreparing = { RuntimePreparer.current },
        allowNetwork = { state.networkAllowed },
        clientScript = { context.assets.open("sandbox/deck").use { it.readBytes() } },
        folderFiles = GrantedFolderFiles(context.applicationContext),
        selectedDsh = { com.meixu6693.dshdeck.harness.HarnessRuntime(context).selection?.root },
        work = state.workspace,
    )

    private fun Map<String, String>.withDsh(): Map<String, String> {
        val root = selectedDsh() ?: return this
        return this + ("PATH" to (GuestEnvironment.PATH + ":" + root + "/bin:" + root + "/node_modules/.bin"))
    }

    private val quota = ShareQuota()
    private class SizeEntry(val bytes: Long, val at: Long)
    private val sizes = ConcurrentHashMap<String, SizeEntry>()
    private fun dir(workspace: String): File = dirs.workspace(WorkspaceKey.parse(workspace))

    private fun requireReady() {
        val s = status()
        if (s !is SandboxStatus.Ready) {
            throw SandboxError("sandbox_unavailable", "The Linux environment is not ready yet.", recoverable = true)
        }
        if (!dirs.rootfs.isDirectory) throw SandboxError("sandbox_unavailable", "The Linux environment store is missing.", recoverable = true)
    }

    override fun status(): SandboxStatus = currentStatus()
    override fun networkAllowed(): Boolean = allowNetwork?.invoke() ?: super.networkAllowed()

    private suspend fun finishGuest(lease: SandboxTree.Lease, entered: Boolean, succeeded: Boolean) {
        try {
            if (entered) withContext(NonCancellable + Dispatchers.IO) {
                work.lock.withLock {
                    if (lease.revoked) work.revoke()
                    work.end(writeBack = succeeded && !lease.revoked)
                }
            }
        } finally {
            lease.close()
        }
    }

    private fun watchExit(lease: SandboxTree.Lease, process: GuestSession) {
        // The process can exit without a caller ever waiting or closing its streams.
        CoroutineScope(Dispatchers.IO).launch {
            val exit = runCatching { process.exited.await() }.getOrDefault(-1)
            runCatching {
                tree.shared { finishGuest(lease, entered = true, succeeded = exit >= 0) }
            }.onFailure { Log.w(TAG, "Workspace writeback failed", it) }
        }
    }

    /** The host work root is the single app authorization domain; its paths inside the guest are /workspace/<dirName>. */
    internal fun workspaceGuestPath(workspace: String): String = "/workspace/${dir(workspace).name}"

    private suspend fun ensureGuestDirectory(path: String) {
        // The file snapshot does not contain empty directories.
        require(path == "/workspace" || path.startsWith("/workspace/"))
        guest.ensureWorkspaceDirectory(dirs.rootfs, path)
    }

    private fun syncClientScript() {
        val expected = runCatching { clientScript() }.getOrNull() ?: return
        guest.writeFile(dirs.rootfs, "/usr/local/bin/deck", expected, 493, true)
    }

    private fun applyNetwork(network: Boolean) {
        val content = if (network) {
            SandboxDns.resolvConf(dnsServers().ifEmpty { FALLBACK_DNS })
        } else ByteArray(0)
        SandboxDns.write(guest, dirs.rootfs, content)
    }

    override suspend fun awaitReady(timeoutMs: Long): SandboxStatus {
        val s = status()
        if (s is SandboxStatus.Ready || s is SandboxStatus.Unsupported) return s
        val job = startPreparing() ?: return status()
        withTimeoutOrNull(timeoutMs) { job.join() }
        return status()
    }

    override suspend fun run(workspace: String, argv: List<String>, cwd: String?, timeoutMs: Long,
        onProgress: (String) -> Unit): CommandResult = runWithPhone(workspace, argv, cwd, timeoutMs, onProgress, null)

    override suspend fun runWithPhone(workspace: String, argv: List<String>, cwd: String?, timeoutMs: Long, onProgress: (String) -> Unit,
        phone: PhoneCommandHandler?): CommandResult {
        val rel = cwd?.takeIf { it.isNotEmpty() }?.let { c ->
            val n = SandboxPaths.normalize(c)?.takeIf(SandboxPaths::isWritable)
                ?: throw SandboxError("path_outside_workspace", "cwd must be a directory inside /workspace.", recoverable = true)
            n.removePrefix(SandboxPaths.WORKSPACE).trimStart('/')
        }.orEmpty()
        requireReady()
        val network = (status() as? SandboxStatus.Ready)?.network == true
        prepare()
        return tree.shared {
            work.lock.withLock { withContext(Dispatchers.IO) {
                val ws = dir(workspace).also {
                    dirs.ensureWorkspace(it)
                    wsMkdirs(it, rel)
                }
                work.begin()
                var started = false
                var commandFailure: Throwable? = null
                try {
                    syncClientScript()
                    applyNetwork(network)
                    val session = if (bridges) bridgeFor(workspace, network, onProgress, phone).open() else null
                    try {
                        val extra = buildMap {
                            put("DECK_CONVERSATION", workspace)
                            session?.let { put("DECK_BRIDGE", it.name); put("DECK_TOKEN", it.token) }
                        }
                        val env = GuestEnvironment.base(
                            home = "/root", network = network, extra = extra,
                        ).withDsh()
                        val guestCwd = if (rel.isEmpty()) workspaceGuestPath(workspace) else workspaceGuestPath(workspace) + "/" + rel
                        ensureGuestDirectory(guestCwd)
                        val outcome = guest.run(dirs.rootfs, argv, guestCwd, env, timeoutMs, onStarted = { started = true })
                        val text = String(outcome.output, Charsets.UTF_8)
                        CommandResult(
                            exitCode = outcome.exitCode,
                            timedOut = outcome.timedOut,
                            killedBySystem = false,
                            durationMs = outcome.durationMs,
                            output = text,
                            droppedBytes = outcome.droppedBytes,
                            network = network,
                        )
                    } finally {
                        session?.close()
                    }
                } catch (failure: Throwable) {
                    commandFailure = failure
                    throw failure
                } finally {
                    sizes.remove(ws.name)
                    try {
                        // Cancellation stops the process. Keep files it wrote before it stopped.
                        withContext(NonCancellable) { work.end(writeBack = started) }
                    } catch (failure: Exception) {
                        if (commandFailure != null) commandFailure.addSuppressed(failure)
                        else if (failure is CancellationException) throw failure
                        else throw SandboxError(
                            "workspace_commit_failed",
                            "The workspace changes could not be written back: ${failure.message}",
                            recoverable = true,
                        )
                    }
                }
            } }
        }
    }

    private fun wsMkdirs(root: File, rel: String) {
        if (rel.isEmpty()) return
        runCatching { files.mkdirs(root, rel) }
    }

    override suspend fun openProcess(workspace: String, argv: List<String>, cwd: String?, environment: Map<String, String>): SandboxProcess =
        openProcess(workspace, argv, cwd, environment, harnessConfig = null)

    internal suspend fun openProcess(
        workspace: String, argv: List<String>, cwd: String?, environment: Map<String, String>,
        harnessConfig: Map<String, ByteArray>?, dshHome: Boolean = false,
        sharedHarnessWorkspaces: Boolean = false,
        phoneMounts: NativeDirectoryMounts? = null,
        startupFiles: Map<String, ByteArray> = emptyMap(),
    ): SandboxProcess {
        val rel = cwd?.takeIf { it.isNotEmpty() }?.let { c ->
            val n = SandboxPaths.normalize(c)?.takeIf(SandboxPaths::isWritable)
                ?: throw SandboxError("path_outside_workspace", "cwd must be a directory inside /workspace.", recoverable = true)
            n.removePrefix(SandboxPaths.WORKSPACE).trimStart('/')
        }.orEmpty()
        require(!sharedHarnessWorkspaces || (dshHome && rel.isEmpty()))
        requireReady()
        val network = (status() as? SandboxStatus.Ready)?.network == true
        prepare()
        val home = if (dshHome) "/opt/deck-dsh-home" else "/workspace"
        val extra = mapOf("DECK_WORK_ROOT" to "/workspace") + environment
        val env = GuestEnvironment.base(home = home, network = network, extra = extra).withDsh()
        val guestCwd = when {
            sharedHarnessWorkspaces -> "/workspace"
            rel.isEmpty() -> workspaceGuestPath(workspace)
            else -> workspaceGuestPath(workspace) + "/" + rel
        }
        return openGuest(workspace, network, harnessConfig, startupFiles) {
            ensureGuestDirectory(guestCwd)
            if (phoneMounts == null) guest.openProcess(dirs.rootfs, argv, guestCwd, env)
            else withContext(Dispatchers.IO) {
                check(sharedHarnessWorkspaces && guest.capabilities.directoryBinds)
                guest.openWithDirectories(dirs.rootfs, argv, guestCwd, env, phoneMounts.prepare(dirs))
            }
        }
    }

    suspend fun openShell(key: WorkspaceKey, cols: Int = 80, rows: Int = 24): SandboxShell = openShell(key.wire, cols, rows)

    override suspend fun openShell(workspace: String, cols: Int, rows: Int): SandboxShell {
        requireReady()
        if (!guest.capabilities.interactiveShell) {
            throw SandboxError("terminal_unavailable", "This runtime has no interactive terminal.", false)
        }
        val network = (status() as? SandboxStatus.Ready)?.network == true
        if (freeBytes() < MIN_FREE_BYTES) {
            throw SandboxError("storage_low", "The phone has less than 500 MB free, so the terminal cannot open.", false)
        }
        prepare()
        val cwd = workspaceGuestPath(workspace)
        val env = GuestEnvironment.base(
            home = cwd, network = network, extra = mapOf("DECK_CONVERSATION" to workspace), terminal = true,
        ).withDsh()
        return openGuest(workspace, network) {
            ensureGuestDirectory(cwd)
            guest.openShell(dirs.rootfs, cwd, cols.coerceIn(1, 1000), rows.coerceIn(1, 1000), env)
        }
    }

    /** Reserve one snapshot for each long-lived guest. Startup and exit must not race a tree reset. */
    private suspend fun <T : GuestSession> openGuest(
        workspace: String,
        network: Boolean,
        config: Map<String, ByteArray>? = null,
        startup: Map<String, ByteArray> = emptyMap(),
        start: suspend () -> T,
    ): T {
        require(startup.keys.all { STARTUP_FILE.matches(it) }) { "Invalid startup file path" }
        val running = AtomicReference<T?>()
        var entered = false
        val lease = tree.lease {
            work.revoke()
            running.get()?.markRevoked()
        }
        fun checkLease() {
            if (lease.revoked) throw SandboxError("sandbox_busy", "The sandbox is being reset.", true)
        }
        try {
            return tree.shared {
                checkLease()
                withContext(Dispatchers.IO) {
                    work.lock.withLock {
                        checkLease()
                        requireReady()
                        dirs.ensureWorkspace(dir(workspace))
                        work.begin()
                        entered = true
                        for ((name, bytes) in config.orEmpty()) {
                            val safe = WorkspacePaths.normalize(name)
                            require(safe == name && ('/' !in safe || safe in RECOVERY_FILES) && bytes.size <= (32 shl 20))
                            guest.writeFile(dirs.rootfs, WorkspacePaths.join(HARNESS_CONFIG, safe), bytes, 420, true)
                        }
                        syncClientScript()
                        applyNetwork(network)
                    }
                }
                checkLease()
                try {
                    for ((path, bytes) in startup) guest.writeFile(dirs.rootfs, path, bytes, 384, true)
                    val process = start()
                    running.set(process)
                    watchExit(lease, process)
                    checkLease()
                    process
                } catch (failure: Throwable) {
                    for (path in startup.keys) {
                        runCatching { guest.writeFile(dirs.rootfs, path, ByteArray(0), 384, true) }
                    }
                    throw failure
                }
            }
        } catch (failure: Throwable) {
            val process = running.get()
            if (process == null) finishGuest(lease, entered, succeeded = false)
            else if (lease.revoked) process.markRevoked() else process.close()
            throw failure
        }
    }

    internal fun harnessWorkRoot(): File = dirs.work
    internal fun harnessDirs(): SandboxDirs = dirs
    internal fun harnessDns(): List<String> = runCatching(dnsServers).getOrNull().orEmpty().ifEmpty { FALLBACK_DNS }
    internal fun workspaceRoot(workspace: String): File = dir(workspace)

    override fun hostPath(workspace: String, sandboxPath: String, forWrite: Boolean): File? {
        val p = SandboxPaths.normalize(sandboxPath) ?: return null
        return when {
            SandboxPaths.isWritable(p) -> SandboxPaths.resolveHost(dir(workspace), p.removePrefix(SandboxPaths.WORKSPACE).trimStart('/'))
            forWrite -> null
            else -> SandboxPaths.resolveHost(dirs.skills, p.removePrefix(SandboxPaths.SKILLS).trimStart('/'))
        }
    }

    override val files: WorkspaceFileGate get() = dirs.gate

    override fun hostRoot(workspace: String, normalized: String, forWrite: Boolean): Pair<File, String>? = when {
        SandboxPaths.isWritable(normalized) -> dir(workspace).also { if (forWrite) it.mkdirs() } to normalized.removePrefix(SandboxPaths.WORKSPACE).trimStart('/')
        forWrite -> null
        else -> dirs.skills to normalized.removePrefix(SandboxPaths.SKILLS).trimStart('/')
    }

    fun uploadCheck(key: WorkspaceKey, sandboxPath: String): WorkspacePathCheck = uploadCheck(key.wire, sandboxPath)

    fun uploadCheck(workspace: String, sandboxPath: String): WorkspacePathCheck {
        hostPath(workspace, sandboxPath, forWrite = true) ?: return WorkspacePathCheck.Outside
        val n = SandboxPaths.normalize(sandboxPath) ?: return WorkspacePathCheck.Outside
        val (root, rel) = hostRoot(workspace, n, forWrite = false) ?: return WorkspacePathCheck.Outside
        return try {
            files.openRead(root, rel).close()
            WorkspacePathCheck.Ok
        } catch (e: SandboxError) {
            if (e.code == WorkspaceFileGate.OUTSIDE) WorkspacePathCheck.Outside else WorkspacePathCheck.NotFound
        }
    }

    override suspend fun share(file: File, name: String): String {
        val export = exporter ?: throw SandboxError("share_unavailable", "Saving files to Downloads is not available in this version.")
        val (within, rel) = withContext(Dispatchers.IO) { workspaceOf(file) }
            ?: throw SandboxError("path_outside_workspace", "Only files inside /workspace can be shared.", recoverable = true)
        val opened = withContext(Dispatchers.IO) { files.openRead(within, rel) }
        return opened.use { g ->
            val reserved = g.size
            quota.reserve(reserved)
            val shared = try {
                export(g, name)
            } catch (e: Throwable) {
                quota.release(reserved)
                throw mapExportError(e)
            }
            quota.settle(reserved, shared.size)
            onShared(shared)
            shared.savedAs
        }
    }

    private fun mapExportError(e: Throwable): Throwable = when (e) {
        is CancellationException, is SandboxError -> e
        is FileTooLarge -> SandboxError("file_too_large", "At most ${ShareRules.MAX_BYTES shr 20} MB can be shared.", recoverable = true)
        is Exception -> {
            Log.w(TAG, "export to Downloads failed", e)
            SandboxError("share_failed", "Saving to Downloads failed.", recoverable = true)
        }
        else -> e
    }

    private fun workspaceOf(file: File): Pair<File, String>? {
        val work = dirs.work.canonicalFile
        if (!work.isDirectory) return null
        val rel = file.canonicalFile.toRelativeString(work).takeIf { !it.startsWith("..") && it.isNotEmpty() && !File(it).isAbsolute } ?: return null
        val first = rel.substringBefore(File.separatorChar)
        return if (first == rel) null else File(work, first) to rel.substringAfter(File.separatorChar).replace(File.separatorChar, '/')
    }

    override fun freeBytes(): Long = dirs.root.takeIf { it.exists() }?.usableSpace ?: dirs.root.parentFile?.usableSpace ?: 0L
    fun workspaceBytes(key: WorkspaceKey): Long = workspaceBytes(key.wire)

    override fun workspaceBytes(workspace: String): Long {
        val ws = dir(workspace)
        val cacheKey = ws.name
        val now = System.currentTimeMillis()
        sizes[cacheKey]?.takeIf { now - it.at < SIZE_CACHE_MS }?.let { return it.bytes }
        val bytes = treeBytes(ws.toPath())
        sizes[cacheKey] = SizeEntry(bytes, now)
        return bytes
    }

    @Synchronized
    override fun saveOutput(workspace: String, text: String): String {
        val root = dir(workspace).apply { mkdirs() }
        var next = (files.list(root, ".deck").mapNotNull { OUT_NAME.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }.maxOrNull() ?: 0) + 1
        repeat(100) {
            val rel = ".deck/out-$next.txt"
            try {
                files.createNew(root, rel, under = ".deck").use { it.write(text.toByteArray(Charsets.UTF_8)) }
                return "${SandboxPaths.WORKSPACE}/$rel"
            } catch (e: SandboxError) {
                if (e.code != WorkspaceFileGate.FILE_EXISTS) throw IOException("cannot save output: ${e.code}")
                next++
            }
        }
        throw IOException("cannot save output: too many files")
    }

    override fun scriptManifest(skillPath: String): List<ScriptEntry> {
        val bytes = skillFiles()["$skillPath/scripts/manifest.json"] ?: return emptyList()
        return ScriptManifest.parse(bytes.toString(Charsets.UTF_8))
    }

    override suspend fun prepare() {
        try { sync() } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w(TAG, "skill sync failed", e) }
    }

    override suspend fun verifyScript(skillPath: String, file: String): Boolean {
        val rel = "$skillPath/$file"
        val expected = skillFiles()[rel] ?: return false
        if (withContext(Dispatchers.IO) { SkillsSync.matches(dirs, rel, expected) }) return true
        prepare()
        return withContext(Dispatchers.IO) { SkillsSync.matches(dirs, rel, expected) }
    }

    private fun bridgeFor(workspace: String, network: Boolean, onProgress: (String) -> Unit, phone: PhoneCommandHandler?): SandboxBridge {
        return SandboxBridge(
            onProgress = onProgress,
            onShare = { path, name ->
                val (f, n) = withContext(Dispatchers.IO) { ShareRules.check(this@AndroidSandbox, workspace, path, name) }
                share(f, n)
            },
            info = { buildJsonObject { put("version", version); put("network", network); put("workspace", SandboxPaths.WORKSPACE) } },
            onPhone = phone?.let { handler -> { tool, args -> handler.call(tool, args) } },
        )
    }

    internal companion object {
        private val OUT_NAME = Regex("^out-(\\d+)\\.txt$")
        private val RECOVERY_FILES = setOf("rescue/package.json", "rescue/client.js", "rescue/host.mjs")
        private val STARTUP_FILE = Regex("""/tmp/\.deck-phone-secret-[a-z]+\.json""")
        const val HARNESS_CONFIG = "/opt/deck-config"

        private fun versionOf(context: Context): String =
            runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()

        internal fun dns(context: Context): List<String> = SandboxDns.servers(context)

        internal fun treeBytes(root: Path): Long {
            if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) return 0
            var total = 0L
            Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (attrs.isRegularFile) total += attrs.size()
                    return FileVisitResult.CONTINUE
                }
                override fun visitFileFailed(file: Path, exc: IOException) = FileVisitResult.CONTINUE
            })
            return total
        }

    }
}
