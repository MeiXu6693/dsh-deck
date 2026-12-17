package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.core.sandbox.WorkspacePaths
import com.meixu6693.dshdeck.core.sandbox.AppineWorkspace
import com.meixu6693.dshdeck.core.sandbox.NativeWorkspaceStoreFs
import com.meixu6693.dshdeck.core.sandbox.LocalWorkspaceBackend
import com.meixu6693.dshdeck.core.sandbox.AppineShell
import com.meixu6693.dshdeck.core.sandbox.AppineRuntime
import com.meixu6693.dshdeck.core.sandbox.AppineProcess
import com.meixu6693.dshdeck.core.sandbox.AppineEnvironment
import android.content.Context
import android.net.ConnectivityManager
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
import com.meixu6693.dshdeck.core.cap.sandbox.RootfsExtractor
import com.meixu6693.dshdeck.core.learn.knowledge.ScriptEntry
import com.meixu6693.dshdeck.core.learn.knowledge.ScriptManifest
import com.meixu6693.dshdeck.core.workspace.SandboxTree
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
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
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

private const val EXIT_TIMEOUT = 124
private const val EXIT_LAUNCHER_ERROR = 125
private const val EXIT_SIGKILL = 128 + 9
private const val FALLBACK_GRACE_MS = 10_000L
private const val DESTROY_GRACE_MS = 3_000L
private const val READER_GRACE_MS = 2_000L
private const val TIMEOUT_SLACK_MS = 500L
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

private val launcherThread = Executors.newSingleThreadExecutor { r -> Thread(r, "deck-sandbox-launcher").apply { isDaemon = true } }
    .asCoroutineDispatcher()

/** [SandboxPort] backed by Appine. Host files stay authoritative; snapshots and writebacks go through the store file interface. */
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
    private val appine: AppineRuntime = SharedAppineRuntime,
    private val selectedDsh: () -> String? = { null },
    private val notifyOverflow: ((String, Int) -> Unit)? = null,
) : SandboxPort {
    override val tree get() = dirs.tree

    constructor(context: Context, state: SandboxState, onShared: (SharedFile) -> Unit = {}) : this(
        SandboxDirs(context), { state.status.value }, { dns(context) }, bridges = true, version = versionOf(context),
        exporter = ShareExporter(context)::export, onShared = onShared, sync = { SkillsSync.sync(SandboxDirs(context)) { state.status.value is SandboxStatus.Ready } },
        skillFiles = { SkillsSync.bundled },
        startPreparing = { RuntimePreparer.ensure(context, retryFailed = true) },
        allowNetwork = { state.networkAllowed },
        clientScript = { context.assets.open("sandbox/deck").use { it.readBytes() } },
        folderFiles = GrantedFolderFiles(context.applicationContext),
        selectedDsh = { com.meixu6693.dshdeck.harness.HarnessRuntime(context).selection?.root },
        notifyOverflow = { label, count ->
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                android.widget.Toast.makeText(
                    context.applicationContext, "$label 有 $count 个文件超出同步上限，已保留在原处，未同步到运行环境。",
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            }
        },
    )

    // Announce each affected root once per sandbox instance, not on every command.
    private fun overflowNotice(label: String): ((Int) -> Unit)? {
        val notify = notifyOverflow ?: return null
        var lastCount = 0
        return { count ->
            if (count != lastCount) notify(label, count)
            lastCount = count
        }
    }

    private val workOverflow = overflowNotice("工作区")
    private val homeOverflow = overflowNotice("DSH 主目录")
    private fun Map<String, String>.withDsh(): Map<String, String> {
        val root = selectedDsh() ?: return this
        return this + ("PATH" to (AppineEnvironment.PATH + ":" + root + "/bin:" + root + "/node_modules/.bin"))
    }

    private val quota = ShareQuota()
    private class SizeEntry(val bytes: Long, val at: Long)
    private val sizes = ConcurrentHashMap<String, SizeEntry>()
    private val storeFs = NativeWorkspaceStoreFs(appine)
    private val workLock = Mutex()
    private var workOpened = false
    private var workStoreKey: String? = null
    private val workSync: AppineWorkspace by lazy {
        AppineWorkspace(
            domain = "app-work:" + dirs.root.canonicalPath,
            backend = LocalWorkspaceBackend("app-work", dirs.work, dirs.gate, writable = true, privateSnapshot = true) { dirs.root.isDirectory },
            store = dirs.rootfs,
            files = storeFs,
            guestRoot = "/workspace",
            journal = File(dirs.root, "work-journal.json"),
            onPrivateOverflow = workOverflow,
        )
    }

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

    private suspend fun ensureWorkReady() {
        val marker = runCatching { appine.readFile(dirs.rootfs, "/etc/deck-runtime.json") }.getOrNull()
        val key = marker?.let { WorkspacePaths.sha256(it) }
        if (!workOpened || key != workStoreKey) {
            workSync.open()
            workOpened = true
            workStoreKey = key
        }
    }

    private suspend fun syncWorkspaceToStore() = workLock.withLock {
        ensureWorkReady()
        workSync.snapshot()
    }

    private suspend fun commitWorkspaceFromStore() = workLock.withLock {
        if (workOpened) workSync.commit()
    }

    /** The host work root is the single app authorization domain; its paths inside the guest are /workspace/<dirName>. */
    internal fun workspaceGuestPath(workspace: String): String = "/workspace/${dir(workspace).name}"

    private suspend fun writeStore(store: File, path: String, bytes: ByteArray, mode: Int = 420) {
        withContext(Dispatchers.IO) { appine.writeFile(store, path, bytes, mode, overwrite = true) }
    }

    private suspend fun ensureGuestDirectory(path: String) {
        // The file snapshot does not contain empty directories.
        require(path == "/workspace" || path.startsWith("/workspace/"))
        val result = appine.run(dirs.rootfs, listOf("/bin/mkdir", "-p", path), "/",
            AppineEnvironment.base(network = false), 10_000)
        if (result.exitCode != 0) throw IOException("Cannot prepare guest working directory")
    }

    private fun syncClientScript() {
        val expected = runCatching { clientScript() }.getOrNull() ?: return
        appine.writeFile(dirs.rootfs, "/usr/local/bin/deck", expected, 493, true)
    }

    private fun applyNetwork(network: Boolean) {
        val content = if (network) {
            dnsServers().ifEmpty { FALLBACK_DNS }.joinToString("") { "nameserver $it\n" }.toByteArray()
        } else ByteArray(0)
        appine.writeFile(dirs.rootfs, "/etc/resolv.conf", content, 420, true)
    }

    private fun syncHostDirToStore(host: File, guest: String, mode: Int = 420) {
        if (!host.isDirectory) return
        val base = host.toPath()
        Files.walk(base).use { paths ->
            for (path in paths) {
                if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) continue
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) continue
                val rel = base.relativize(path).joinToString("/") { it.fileName.toString() }
                val safe = WorkspacePaths.normalize(rel)
                val bytes = dirs.gate.openRead(host, safe).use { g ->
                    if (g.size > 32L shl 20) throw IOException("file too large to import into the store")
                    g.read(0, g.size.toInt())
                }
                appine.writeFile(dirs.rootfs, WorkspacePaths.join(guest, safe), bytes, mode, true)
            }
        }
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
        val timeoutSec = ((timeoutMs + 999) / 1000).coerceIn(1, 3600).toInt()
        val result = workLock.withLock {
            ensureWorkReady()
            withContext(Dispatchers.IO) {
                val ws = dir(workspace).also {
                    dirs.ensureBindSources(it)
                    wsMkdirs(it, rel)
                }
                syncWorkspaceToStoreUnlocked()
                syncClientScript()
                applyNetwork(network)
                val session = if (bridges) bridgeFor(workspace, network, onProgress, phone).open() else null
                try {
                    val extra = buildMap {
                        put("DECK_CONVERSATION", workspace)
                        session?.let { put("DECK_BRIDGE", it.name); put("DECK_TOKEN", it.token) }
                    }
                    val env = AppineEnvironment.base(
                        home = "/root", network = network, extra = extra,
                    ).withDsh()
                    val guestCwd = if (rel.isEmpty()) workspaceGuestPath(workspace) else workspaceGuestPath(workspace) + "/" + rel
                    val outcome = withContext(Dispatchers.IO) {
                        ensureGuestDirectory(guestCwd)
                        appine.run(dirs.rootfs, argv, guestCwd, env, timeoutMs)
                    }
                    val text = String(outcome.output, Charsets.UTF_8)
                    val timedOut = outcome.timedOut || launcherTimedOut(outcome.exitCode, outcome.durationMs, timeoutSec)
                    CommandResult(
                        exitCode = if (outcome.timedOut) EXIT_TIMEOUT else outcome.exitCode,
                        timedOut = timedOut,
                        killedBySystem = false,
                        durationMs = outcome.durationMs,
                        output = text,
                        droppedBytes = outcome.droppedBytes,
                        network = network,
                    )
                } finally {
                    session?.close()
                }
            }
        }
        sizes.remove(dir(workspace).name)
        val commitFailure = try {
            commitWorkspaceFromStore(); null
        } catch (e: Throwable) {
            e
        }
        if (commitFailure != null) {
            if (commitFailure is CancellationException) throw commitFailure
            throw SandboxError(
                "workspace_commit_failed",
                "The command finished but its workspace changes could not be written back: ${commitFailure.message}",
                recoverable = true,
            )
        }
        return result
    }

    private suspend fun syncWorkspaceToStoreUnlocked() {
        ensureWorkReady()
        workSync.snapshot()
    }

    private fun wsMkdirs(root: File, rel: String) {
        if (rel.isEmpty()) return
        runCatching { files.mkdirs(root, rel) }
    }

    override suspend fun openProcess(workspace: String, argv: List<String>, cwd: String?, environment: Map<String, String>): SandboxProcess =
        openProcess(workspace, argv, cwd, environment, harnessRuntime = null)

    internal suspend fun openProcess(
        workspace: String, argv: List<String>, cwd: String?, environment: Map<String, String>,
        harnessRuntime: File?, harnessConfig: File? = null, harnessHome: File? = null,
        sharedHarnessWorkspaces: Boolean = false,
        startupFiles: Map<String, ByteArray> = emptyMap(),
    ): SandboxProcess {
        val rel = cwd?.takeIf { it.isNotEmpty() }?.let { c ->
            val n = SandboxPaths.normalize(c)?.takeIf(SandboxPaths::isWritable)
                ?: throw SandboxError("path_outside_workspace", "cwd must be a directory inside /workspace.", recoverable = true)
            n.removePrefix(SandboxPaths.WORKSPACE).trimStart('/')
        }.orEmpty()
        require(!sharedHarnessWorkspaces || (harnessHome != null && rel.isEmpty()))
        requireReady()
        val network = (status() as? SandboxStatus.Ready)?.network == true
        prepare()
        val homeSync = harnessHome?.let { home ->
            home.mkdirs()
            AppineWorkspace(
                domain = "harness-home:" + home.canonicalPath,
                backend = LocalWorkspaceBackend("harness-home", home, dirs.gate, writable = true, privateSnapshot = true) { home.isDirectory },
                store = dirs.rootfs, files = storeFs, guestRoot = "/opt/deck-dsh-home",
                journal = File(dirs.root, "home-journal.json"),
                onPrivateOverflow = homeOverflow,
            )
        }
        val lease = tree.lease(onRevoke = {
            Log.i(TAG, "tree lease revoked; closing host process")
        })
        try {
            workLock.withLock {
                ensureWorkReady()
                withContext(Dispatchers.IO) {
                    dirs.ensureBindSources(dir(workspace))
                    if (sharedHarnessWorkspaces) dirs.work.mkdirs()
                    val snapshotStart = System.nanoTime()
                    workSync.snapshot()
                    if (harnessConfig != null) syncHostDirToStore(harnessConfig, "/opt/deck-config")
                    homeSync?.let { it.open(); it.snapshot() }
                    if (android.os.Build.VERSION.SDK_INT >= 29) Log.i("DeckStart", "snapshotMs=${(System.nanoTime() - snapshotStart) / 1_000_000}")
                    if (homeSync != null && harnessConfig?.resolve("deck-register-bundle.cjs")?.isFile == true) {
                        val root = checkNotNull(selectedDsh())
                        val dshHome = "/opt/deck-dsh-home"
                        val marker = appine.readFile(
                            dirs.rootfs,
                            "$dshHome/profiles/web/.deck-default-plugins/dsh-deck-bridge",
                        )?.decodeToString().orEmpty()
                        val registered = marker.lineSequence().any { it == "registry" }
                        val runtimeSeed = appine.readFile(
                            dirs.rootfs,
                            "$root/node_modules/dsh-deck-bridge/package.json",
                        ) != null
                        if (!registered || runtimeSeed) {
                            val result = appine.run(dirs.rootfs, listOf("/usr/bin/node", "/opt/deck-config/deck-register-bundle.cjs"),
                                root, AppineEnvironment.base(network = false, extra = mapOf("DSH_HOME" to dshHome)), 30_000)
                            check(!result.timedOut && result.exitCode == 0) { "Failed to register the Deck plugin bundle" }
                        }
                    }
                    syncClientScript()
                    for ((path, bytes) in startupFiles) {
                        check(path.startsWith("/tmp/.deck-phone-secret-") && !path.contains("..")) {
                            "Invalid startup file path: $path"
                        }
                        appine.writeFile(dirs.rootfs, path, bytes, 384, true)
                    }
                    applyNetwork(network)
                }
            }
            val home = if (harnessHome != null) "/opt/deck-dsh-home" else "/workspace"
            val extra = LinkedHashMap(environment)
            if ("DECK_WORK_ROOT" !in extra) extra["DECK_WORK_ROOT"] = "/workspace"
            val env = AppineEnvironment.base(
                home = home, network = network, extra = extra,
            ).withDsh()
            val guestCwd = when {
                sharedHarnessWorkspaces -> "/workspace"
                rel.isEmpty() -> workspaceGuestPath(workspace)
                else -> workspaceGuestPath(workspace) + "/" + rel
            }
            ensureGuestDirectory(guestCwd)
            val process = try {
                appine.openProcess(dirs.rootfs, argv, guestCwd, env)
            } catch (failure: Throwable) {
                for (path in startupFiles.keys) {
                    runCatching { appine.writeFile(dirs.rootfs, path, ByteArray(0), 384, true) }
                }
                throw failure
            }
            if (lease.revoked) {
                process.close()
                throw SandboxError("sandbox_busy", "The sandbox is being reset; try again later.", recoverable = true)
            }
            return SandboxProcessHandle(process, lease) {
                var failure: Throwable? = null
                try {
                    commitWorkspaceFromStore()
                } catch (e: Throwable) {
                    failure = e
                }
                try {
                    homeSync?.commit()
                } catch (e: Throwable) {
                    if (failure == null) failure = e else failure.addSuppressed(e)
                }
                if (failure != null) Log.w(TAG, "process writeback failed", failure)
            }
        } catch (e: Throwable) {
            lease.close()
            throw e
        }
    }

    suspend fun openShell(key: WorkspaceKey, cols: Int = 80, rows: Int = 24): SandboxShell = openShell(key.wire, cols, rows)

    override suspend fun openShell(workspace: String, cols: Int, rows: Int): SandboxShell {
        requireReady()
        val network = (status() as? SandboxStatus.Ready)?.network == true
        if (freeBytes() < MIN_FREE_BYTES) {
            throw SandboxError("storage_low", "The phone has less than 500 MB free, so the terminal cannot open.", recoverable = false)
        }
        val c = cols.coerceIn(1, 1000)
        val r = rows.coerceIn(1, 1000)
        prepare()
        val revoked = MutableStateFlow(false)
        val shellRef = AtomicReference<AppineShell?>(null)
        val lease = tree.lease(onRevoke = {
            revoked.value = true
            shellRef.get()?.markRevoked()
        })
        try {
            workLock.withLock {
                ensureWorkReady()
                withContext(Dispatchers.IO) {
                    dir(workspace).also { dirs.ensureBindSources(it) }
                    workSync.snapshot()
                    syncClientScript()
                    applyNetwork(network)
                }
            }
            val env = AppineEnvironment.base(
                home = workspaceGuestPath(workspace), network = network,
                extra = mapOf("DECK_CONVERSATION" to workspace), terminal = true,
            ).withDsh()
            ensureGuestDirectory(workspaceGuestPath(workspace))
            val shell = appine.openShell(dirs.rootfs, workspaceGuestPath(workspace), c, r, env)
            shellRef.set(shell)
            if (lease.revoked) {
                shell.markRevoked()
                throw SandboxError("sandbox_busy", "The sandbox is being reset; try again later.", recoverable = true)
            }
            return SandboxTerminalShell(shell, lease, revoked, {
                thread(isDaemon = true, name = "deck-terminal-writeback") {
                    runBlocking { runCatching { commitWorkspaceFromStore() } }
                }
            })
        } catch (e: Throwable) {
            lease.close()
            throw e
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
        removeLegacyMirrorExports()
        try { sync() } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w(TAG, "skill sync failed", e) }
    }

    /** Old installs wrote mirror exports into the store. Remove them so login shells use the user's own npm config. */
    private suspend fun removeLegacyMirrorExports() {
        if (!dirs.rootfs.isDirectory) return
        val key = dirs.rootfs.absolutePath
        if (key in legacyMirrorCleanupDone) return
        val present = try {
            appine.readFile(dirs.rootfs, "/etc/profile.d/99-deck-mirrors.sh") != null ||
                appine.readFile(dirs.rootfs, "/opt/deck/mirrors.sh") != null
        } catch (e: IOException) {
            Log.w(TAG, "cannot inspect legacy guest mirror exports", e)
            return
        }
        if (present) {
            val result = try {
                appine.run(
                    dirs.rootfs,
                    listOf("/bin/rm", "-f", "/etc/profile.d/99-deck-mirrors.sh", "/opt/deck/mirrors.sh"),
                    "/",
                    AppineEnvironment.base(network = false),
                    10_000,
                )
            } catch (e: IOException) {
                Log.w(TAG, "cannot remove legacy guest mirror exports", e)
                return
            }
            if (result.timedOut || result.exitCode != 0) {
                Log.w(TAG, "cannot remove legacy guest mirror exports (exit " + result.exitCode + ")")
                return
            }
        }
        legacyMirrorCleanupDone.add(key)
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

    internal fun launcherTimedOut(exitCode: Int, durationMs: Long, timeoutSec: Int): Boolean =
        exitCode == EXIT_TIMEOUT && durationMs >= timeoutSec * 1000L - TIMEOUT_SLACK_MS

    internal companion object {
        private val OUT_NAME = Regex("^out-(\\d+)\\.txt$")
        private val legacyMirrorCleanupDone: MutableSet<String> = ConcurrentHashMap.newKeySet()

        private fun versionOf(context: Context): String =
            runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()

        internal fun dns(context: Context): List<String> {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return emptyList()
            val lp = cm.getLinkProperties(cm.activeNetwork ?: return emptyList()) ?: return emptyList()
            return lp.dnsServers.mapNotNull { it.hostAddress }
        }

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

        /** Kept for JVM launch/cleanup tests; production execution uses AppineRuntime. */
        internal suspend fun launch(
            cmd: List<String>, env: Map<String, String>, limitMs: Long,
            start: (ProcessBuilder) -> Process = ProcessBuilder::start,
        ): ProcOutcome {
            val begin = System.nanoTime()
            var started: Process? = null
            try {
                withContext(launcherThread + NonCancellable) {
                    started = start(ProcessBuilder(cmd).redirectErrorStream(true).apply {
                        environment().clear()
                        environment().putAll(env)
                    })
                }
            } catch (e: CancellationException) {
                started?.let(::abandon)
                throw e
            }
            val p = started!!
            val collector = OutputCollector()
            val reader = thread(isDaemon = true, name = "deck-sandbox-output") { runCatching { p.inputStream.use(collector::drain) } }
            try {
                currentCoroutineContext().ensureActive()
                p.outputStream.close()
                val finished = runInterruptible(Dispatchers.IO) { p.waitFor(limitMs, TimeUnit.MILLISECONDS) }
                if (!finished) p.destroyForcibly()
                val code = runInterruptible(Dispatchers.IO) { p.waitFor() }
                runInterruptible(Dispatchers.IO) { reader.join(READER_GRACE_MS) }
                if (reader.isAlive) runCatching { p.inputStream.close() }
                val (bytes, dropped) = collector.snapshot()
                return ProcOutcome(code, bytes, dropped, !finished, (System.nanoTime() - begin) / 1_000_000)
            } catch (e: CancellationException) {
                abandon(p)
                throw e
            }
        }

        private fun abandon(p: Process) {
            p.destroy()
            thread(isDaemon = true, name = "deck-sandbox-reaper") { if (!p.waitFor(DESTROY_GRACE_MS, TimeUnit.MILLISECONDS)) p.destroyForcibly() }
        }
    }
}

/** Closes the Appine process and releases the store lease; writeback runs asynchronously off the caller's thread. */
private class SandboxProcessHandle(
    private val process: SandboxProcess,
    private val lease: SandboxTree.Lease,
    private val onClose: suspend () -> Unit,
) : SandboxProcess {
    override val stdin get() = process.stdin
    override val stdout get() = process.stdout
    override val stderr get() = process.stderr
    override fun isAlive(): Boolean = process.isAlive()
    override fun awaitExit(): Int = process.awaitExit()
    override fun close() {
        runCatching { process.close() }
        lease.close()
        thread(isDaemon = true, name = "deck-process-writeback") {
            runBlocking { runCatching { onClose() } }
        }
    }
}

/** Terminal shell wrapper that commits workspace changes when the shell exits or is closed. */
private class SandboxTerminalShell(
    private val shell: AppineShell,
    private val lease: SandboxTree.Lease,
    private val revokedFlow: MutableStateFlow<Boolean>,
    private val onExit: () -> Unit,
) : SandboxShell {
    override val input get() = shell.input
    override val output get() = shell.output
    override val exited: Deferred<Int> = shell.exited
    override val revoked: StateFlow<Boolean> = revokedFlow.asStateFlow()
    private val done = java.util.concurrent.atomic.AtomicBoolean(false)
    init {
        thread(isDaemon = true, name = "deck-terminal-exit") {
            runBlocking { runCatching { shell.exited.await() } }
            complete()
        }
    }
    private fun complete() {
        if (done.compareAndSet(false, true)) {
            lease.close()
            onExit()
        }
    }
    override fun resize(cols: Int, rows: Int) = shell.resize(cols, rows)
    override fun close() {
        runCatching { shell.close() }
        complete()
    }
}
