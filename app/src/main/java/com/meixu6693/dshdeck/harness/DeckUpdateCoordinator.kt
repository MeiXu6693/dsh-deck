package com.meixu6693.dshdeck.harness

import android.content.Intent
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.about.ApkRejected
import com.meixu6693.dshdeck.about.AppVersion
import com.meixu6693.dshdeck.about.CheckStatus
import com.meixu6693.dshdeck.about.DownloadPhase
import com.meixu6693.dshdeck.about.ReleaseInfo
import com.meixu6693.dshdeck.webshell.WebShellActivity
import com.meixu6693.dshdeck.webshell.WebShellHostKeeper
import java.lang.ref.WeakReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * One npm queue for the local runtime. The APK has its own download job.
 *
 * Deck plugins are installed and updated by DSH's plugin page; the app only seeds the
 * Deck bundle on first start and never tracks individual plugin versions.
 */
internal object DeckUpdateCoordinator {
    private enum class Item(val key: String) {
        Runtime("runtime"),
        Apk("apk"),
    }

    private enum class Phase {
        Idle, Checking, CheckFailed, Current, Unavailable, Available, Queued, Downloading,
        Applying, Done, Failed, Waiting, Permission, Opening, Install,
    }

    private data class Row(
        val current: String = "",
        val version: String = "",
        val phase: Phase = Phase.Idle,
        val message: String = "",
        val received: Long = 0,
        val total: Long = 0,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val npmItems = listOf(Item.Runtime)
    private val rows = Item.entries.associateWith { Row() }.toMutableMap()
    private val queue = ArrayDeque<Item>()
    private val failedNpm = mutableSetOf<Item>()
    private var channel: HarnessChannel? = null
    private var npmRunning = false
    private var apkRelease: ReleaseInfo? = null
    private var activity = WeakReference<WebShellActivity>(null)

    @Synchronized
    fun snapshot(): JSONObject = JSONObject()
        .put("channel", channel?.tag.orEmpty())
        .put("npmRunning", npmRunning)
        .put("rows", JSONObject().apply {
            for ((item, row) in rows) {
                val entry = JSONObject()
                    .put("current", row.current)
                    .put("version", row.version)
                    .put("phase", row.phase.name.lowercase())
                    .put("message", row.message)
                    .put("received", row.received)
                    .put("total", row.total)
                put(item.key, entry)
            }
        })

    @Synchronized
    fun npmBusy(): Boolean = npmRunning || npmItems.any { row(it).phase == Phase.Checking }

    @Synchronized
    fun check(app: DeckApp, selectedChannel: HarnessChannel): Boolean {
        if (npmBusy() || row(Item.Apk).phase in setOf(Phase.Checking, Phase.Downloading, Phase.Opening, Phase.Install)) {
            return false
        }
        if (HarnessChannelInstaller.snapshot().busy) return false
        channel = selectedChannel
        val npm = HarnessNpmInstaller(app)
        val runtime = HarnessRuntime(app)
        for (item in Item.entries) {
            // An already downloaded APK can still be used after rechecking the npm versions.
            if (item == Item.Apk && row(item).phase in setOf(Phase.Waiting, Phase.Permission)) continue
            rows[item] = row(item).copy(phase = Phase.Checking, version = "", message = "")
            scope.launch {
                var current = ""
                try {
                    current = when (item) {
                        Item.Runtime -> runtime.activeIdentity?.version.orEmpty()
                        Item.Apk -> BuildConfig.VERSION_NAME
                    }
                    val latest = when (item) {
                        Item.Runtime -> npm.resolveVersion(selectedChannel)
                        Item.Apk -> {
                            app.updates.check(manual = true)
                            val result = app.updates.state.value
                            check(result.status == CheckStatus.Done) { "无法读取 Deck 发布信息" }
                            setRelease(result.update)
                            result.update?.version ?: result.latest?.version.orEmpty()
                        }
                    }
                    val phase = when (item) {
                        Item.Runtime -> if (latest == current && runtime.activeIdentity?.channel == selectedChannel) Phase.Current else Phase.Available
                        Item.Apk -> when {
                            getRelease() == null -> Phase.Current
                            getRelease()?.apkUrl == null -> Phase.Unavailable
                            !app.apkUpdater.canSelfUpdate() -> Phase.Unavailable
                            else -> Phase.Available
                        }
                        else -> if (current.isEmpty() || AppVersion.isNewer(latest, current)) Phase.Available else Phase.Current
                    }
                    val message = if (item == Item.Apk && getRelease()?.apkUrl != null && !app.apkUpdater.canSelfUpdate()) {
                        app.getString(R.string.about_update_different_package)
                    } else {
                        ""
                    }
                    save(item, Row(current, latest, phase, message = message))
                    if (phase == Phase.Current) synchronized(this@DeckUpdateCoordinator) { failedNpm.remove(item) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    save(item, Row(current = current, phase = Phase.CheckFailed, message = errorText(app, failure)))
                } finally {
                    if (item != Item.Apk) tryOpenInstaller(app)
                }
            }
        }
        return true
    }

    @Synchronized
    fun start(app: DeckApp, key: String): Boolean {
        val selectedChannel = channel ?: return false
        if (HarnessChannelInstaller.snapshot().busy) return false
        val requested = when (key) {
            "all" -> Item.entries
            else -> listOf(Item.entries.firstOrNull { it.key == key } ?: return false)
        }
        if (key == "all" && rows.values.any { it.phase in setOf(Phase.Checking, Phase.CheckFailed, Phase.Idle) }) return false
        val available = requested.filter { row(it).phase in setOf(Phase.Available, Phase.Failed) }
        // 后台更新靠前台服务保活，也让用户在通知栏看得到进度。
        if (available.isNotEmpty()) DeckUpdateService.start(app)
        for (item in npmItems.filter { it in available }) {
            rows[item] = row(item).copy(phase = Phase.Queued, message = "")
            queue.addLast(item)
        }
        if (!npmRunning && queue.isNotEmpty()) {
            npmRunning = true
            scope.launch { drainNpm(app, selectedChannel) }
        }
        if (Item.Apk in available) {
            val release = apkRelease ?: return false
            rows[Item.Apk] = row(Item.Apk).copy(phase = Phase.Downloading, received = 0, total = 0, message = "")
            scope.launch { downloadApk(app, release) }
        }
        if (Item.Apk in requested && row(Item.Apk).phase in setOf(Phase.Permission, Phase.Waiting)) {
            scope.launch { tryOpenInstaller(app, userRequested = true) }
            return true
        }
        return available.isNotEmpty()
    }

    private suspend fun drainNpm(app: DeckApp, selectedChannel: HarnessChannel) {
        val npm = HarnessNpmInstaller(app)
        val runtime = HarnessRuntime(app)
        var restart = false
        while (true) {
            val item = synchronized(this) {
                queue.removeFirstOrNull().also {
                    // Release the queue atomically so a click cannot be stranded between workers.
                    if (it == null && !restart) npmRunning = false
                }
            }
            if (item == null) {
                if (!restart) break
                // Host startup reports its own errors. The installed files are already active.
                runCatching { WebShellHostKeeper.restart(app) }
                    .onFailure { android.util.Log.w("DeckUpdates", "Could not restart DSH", it) }
                restart = false
                continue
            }
            val version = row(item).version
            try {
                val progress: (HarnessNpmInstaller.Phase, NpmInstallProgress) -> Unit = { phase, counts ->
                    // 有总包数就按已解包的个数走百分比；没有就退回计数文案（不确定态）。
                    val sized = counts.expected > 0
                    val message = when (phase) {
                        HarnessNpmInstaller.Phase.Preparing -> "正在准备本地运行环境"
                        HarnessNpmInstaller.Phase.Installing -> if (sized) {
                            "已解包 ${counts.unpacked}/${counts.expected} 个包"
                        } else {
                            "已下载 ${counts.archives} 个归档，已解包 ${counts.unpacked} 个包"
                        }
                        HarnessNpmInstaller.Phase.Done -> "正在应用"
                    }
                    change(
                        item,
                        if (phase == HarnessNpmInstaller.Phase.Done) Phase.Applying else Phase.Downloading,
                        message,
                        received = if (sized) counts.unpacked.toLong() else 0,
                        total = if (sized) counts.expected.toLong() else 0,
                    )
                }
                if (item == Item.Runtime) {
                    if (runtime.activeIdentity?.version == version) {
                        val activeIdentity = checkNotNull(runtime.activeIdentity)
                        runtime.recordChannel(activeIdentity, selectedChannel)
                        HarnessSettings(app).updateChannel = selectedChannel
                    } else {
                        npm.install(selectedChannel, version, onPhase = progress)
                        restart = true
                    }
                }
                synchronized(this) { failedNpm.remove(item) }
                save(item, row(item).copy(current = version, phase = Phase.Done, message = ""))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                synchronized(this) { failedNpm.add(item) }
                change(item, Phase.Failed, errorText(app, failure))
            }
        }
        tryOpenInstaller(app)
    }

    private suspend fun downloadApk(app: DeckApp, release: ReleaseInfo) {
        try {
            app.apkUpdater.download(release)
            while (true) {
                val progress = app.apkUpdater.state(release)
                save(Item.Apk, row(Item.Apk).copy(received = progress.bytes, total = progress.total))
                when (progress.phase) {
                    DownloadPhase.Ready -> {
                        change(Item.Apk, Phase.Waiting)
                        tryOpenInstaller(app)
                        return
                    }
                    DownloadPhase.Failed, DownloadPhase.Idle -> error("APK 下载失败")
                    DownloadPhase.Paused -> change(Item.Apk, Phase.Downloading, "系统已暂停下载，等待网络")
                    DownloadPhase.Downloading -> change(Item.Apk, Phase.Downloading)
                }
                delay(700)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            change(Item.Apk, Phase.Failed, errorText(app, failure))
        }
    }

    /** 还有没有在跑的更新步骤；前台服务据此决定停不停。 */
    @Synchronized
    fun active(): Boolean = npmRunning || rows.values.any {
        it.phase in setOf(Phase.Checking, Phase.Queued, Phase.Downloading, Phase.Applying)
    }

    /** 通知栏用的一句话；没在跑时返回 null。percent < 0 表示总数还未知。 */
    @Synchronized
    fun summary(): UpdateSummary? {
        if (!active()) return null
        val order = listOf(Item.Runtime, Item.Apk)
        val item = order.firstOrNull { row(it).phase in setOf(Phase.Downloading, Phase.Applying) }
            ?: order.firstOrNull { row(it).phase == Phase.Queued }
            ?: order.first()
        val state = row(item)
        val title = when (item) {
            Item.Runtime -> "正在更新 DSH 运行时"
            Item.Apk -> "正在下载 Deck 安装包"
        }
        val percent = if (state.total > 0) ((state.received * 100) / state.total).toInt().coerceIn(0, 100) else -1
        val detail = buildList {
            if (state.current.isNotEmpty() && state.version.isNotEmpty()) add("${state.current} → ${state.version}")
            if (state.message.isNotEmpty()) add(state.message)
            if (percent >= 0) add("$percent%")
        }.joinToString(" · ").ifEmpty { "准备中" }
        return UpdateSummary(title, detail, percent)
    }

    internal data class UpdateSummary(val title: String, val detail: String, val percent: Int)

    fun resume(context: WebShellActivity) {
        synchronized(this) { activity = WeakReference(context) }
        scope.launch { tryOpenInstaller(context.application as DeckApp) }
    }

    @Synchronized
    fun pause(context: WebShellActivity) {
        if (activity.get() === context) activity.clear()
    }

    @Synchronized
    fun installerReturned() {
        if (row(Item.Apk).phase == Phase.Install) change(Item.Apk, Phase.Permission, "点按继续安装")
    }

    private suspend fun tryOpenInstaller(app: DeckApp, userRequested: Boolean = false) {
        val candidate = withContext(Dispatchers.Main) {
            synchronized(this@DeckUpdateCoordinator) {
                val phase = row(Item.Apk).phase
                if (phase != Phase.Waiting && phase != Phase.Permission) return@synchronized null
                if (npmBusy() || HarnessChannelInstaller.snapshot().busy) {
                    change(Item.Apk, Phase.Waiting, "APK 已下载，等待 npm 更新完成")
                    return@synchronized null
                }
                if (failedNpm.isNotEmpty()) {
                    change(Item.Apk, Phase.Waiting, "APK 已下载，请先重试失败的 npm 更新")
                    return@synchronized null
                }
                val host = activity.get() ?: return@synchronized null
                if (phase == Phase.Permission && !userRequested) return@synchronized null
                if (!app.packageManager.canRequestPackageInstalls()) {
                    try {
                        change(Item.Apk, Phase.Permission, "请允许 Deck 安装应用")
                        host.requestDeckApkPermission()
                    } catch (failure: Exception) {
                        change(Item.Apk, Phase.Permission, errorText(app, failure))
                    }
                    return@synchronized null
                }
                val release = apkRelease ?: return@synchronized null
                change(Item.Apk, Phase.Opening)
                release
            }
        } ?: return

        try {
            val intent = app.apkUpdater.installIntent(candidate)
            withContext(Dispatchers.Main) {
                synchronized(this@DeckUpdateCoordinator) {
                    val host = activity.get()
                    if (host == null || npmBusy() || HarnessChannelInstaller.snapshot().busy || failedNpm.isNotEmpty()) {
                        change(Item.Apk, Phase.Waiting, "APK 已下载，等待 npm 更新完成并返回 Deck")
                        return@synchronized
                    }
                    change(Item.Apk, Phase.Install, "请在 Android 安装器中确认")
                    host.openDeckApkInstaller(intent)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            change(Item.Apk, Phase.Failed, errorText(app, failure))
        }
    }

    fun permissionReturned(app: DeckApp) {
        if (!app.packageManager.canRequestPackageInstalls()) return
        synchronized(this) {
            if (row(Item.Apk).phase == Phase.Permission) change(Item.Apk, Phase.Waiting)
        }
        scope.launch { tryOpenInstaller(app) }
    }

    @Synchronized private fun row(item: Item) = rows.getValue(item)
    @Synchronized private fun save(item: Item, row: Row) { rows[item] = row }
    @Synchronized private fun change(
        item: Item,
        phase: Phase,
        message: String = "",
        received: Long? = null,
        total: Long? = null,
    ) {
        val next = row(item).copy(phase = phase, message = message)
        rows[item] = if (received == null && total == null) {
            next
        } else {
            next.copy(received = received ?: next.received, total = total ?: next.total)
        }
    }
    @Synchronized private fun setRelease(release: ReleaseInfo?) { apkRelease = release }
    @Synchronized private fun getRelease() = apkRelease

    private fun errorText(app: DeckApp, failure: Exception): String {
        if (failure is ApkRejected) {
            return app.getString(when (failure.reason) {
                ApkRejected.Reason.Corrupt -> R.string.about_update_bad_file
                ApkRejected.Reason.DifferentPackage -> R.string.about_update_different_package
                ApkRejected.Reason.NotNewer -> R.string.about_update_not_newer
                ApkRejected.Reason.Signer -> R.string.about_update_bad_signer
            })
        }
        android.util.Log.w("DeckUpdates", "Update step failed", failure)
        return failure.message?.lineSequence()?.firstOrNull()?.take(220) ?: "更新失败"
    }
}
