package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.about.ApkRejected
import com.meixu6693.dshdeck.about.CheckStatus
import com.meixu6693.dshdeck.about.DownloadPhase
import com.meixu6693.dshdeck.about.ReleaseInfo
import com.meixu6693.dshdeck.webshell.WebShellActivity
import com.meixu6693.dshdeck.webshell.WebShellHostKeeper
import java.lang.ref.WeakReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * The local runtime and the APK can download concurrently. Wait for activation before opening Android’s installer.
 *
 * The Android Use bridge is updated through DSH's plugin manager, not by reinstalling
 * the DSH runtime. Without HMR, it takes effect after the host restarts.
 */
internal object DeckUpdateCoordinator {
    enum class Item(val key: String) {
        Runtime("runtime"),
        Plugin("plugin"),
        Apk("apk"),
    }

    enum class Phase {
        Idle, Checking, CheckFailed, Current, Unavailable, Available, Downloading,
        Applying, Done, Failed, Waiting, Permission, Opening, Install;

        val live get() = this == Checking || this == Downloading || this == Applying
        val pendingInstall get() = this == Waiting || this == Permission
        val downloadable get() = this == Available || this == Failed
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
    private val rows = Item.entries.associateWith { Row() }.toMutableMap()
    private var channel: HarnessChannel? = null
    private var apkRelease: ReleaseInfo? = null
    private var activity = WeakReference<WebShellActivity>(null)

    @Synchronized
    fun snapshot(): JSONObject = JSONObject()
        .put("channel", channel?.tag.orEmpty())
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

    private fun busy(runtime: Phase, plugin: Phase, apk: Phase) =
        runtime.live || plugin.live || apk.live || apk == Phase.Opening || apk == Phase.Install

    /** Decide from the current rows under the same lock that starts the jobs. */
    internal fun request(key: String, runtime: Phase, plugin: Phase, apk: Phase): Set<Item> {
        if (busy(runtime, plugin, apk)) return emptySet()
        if (key == "all" && listOf(runtime, plugin, apk).any {
                it == Phase.CheckFailed || it == Phase.Idle
            }) return emptySet()
        return buildSet {
            if ((key == "all" || key == Item.Runtime.key) && runtime.downloadable) add(Item.Runtime)
            if ((key == "all" || key == Item.Plugin.key) && plugin.downloadable) add(Item.Plugin)
            if (key == Item.Apk.key && (apk.downloadable || apk.pendingInstall) ||
                key == "all" && apk.downloadable) add(Item.Apk)
        }
    }

    // Bridge calls the same pluginManager Remote as DSH's plugin page. A page
    // can claim a job only once. A late reply cannot complete a newer request.
    private class PluginJob(val target: String) {
        val id = java.util.UUID.randomUUID().toString()
        var claimed = false
        val reply = CompletableDeferred<JSONObject>()
    }
    private var pluginJob: PluginJob? = null

    @Synchronized
    fun takePluginJob(): String? {
        val job = pluginJob ?: return null
        if (job.claimed) return null
        job.claimed = true
        return JSONObject().put("id", job.id).put("target", job.target).toString()
    }

    @Synchronized
    fun finishPluginJob(id: String, json: String): Boolean {
        val job = pluginJob ?: return false
        if (!job.claimed || id != job.id || json.length > 4096) return false
        val result = runCatching { JSONObject(json) }.getOrNull() ?: return false
        return job.reply.complete(result)
    }

    private suspend fun awaitPlugin(job: PluginJob): Row {
        val timeout = if (job.target.isEmpty()) 180_000L else 900_000L
        val response = try {
            withTimeoutOrNull(5_000L) { job.reply.await() } ?: run {
                if (!synchronized(this) { job.claimed }) {
                    check(job.target.isEmpty()) { "插件请求未被接收，请先更新 Android Use 组合包" }
                    return Row(phase = Phase.Unavailable, message = "请先在 DSH 插件页更新 Android Use 组合包并重启")
                }
                withTimeoutOrNull(timeout) { job.reply.await() } ?: error("插件请求超时，请在插件页确认结果")
            }
        } finally {
            synchronized(this) { if (pluginJob === job) pluginJob = null }
        }
        if (job.target.isEmpty() && response.optBoolean("unavailable")) {
            return Row(phase = Phase.Unavailable, message = "DSH 插件管理器尚未就绪，请稍后重新检查")
        }
        check(response.optBoolean("ok")) { pluginErrorText(response.optString("error")) }
        val installed = response.getString("installed")
        val target = response.optString("target", installed)
        if (job.target.isNotEmpty()) {
            check(installed == job.target) { "插件版本未确认，请重新检查" }
            return Row(installed, installed, Phase.Done)
        }
        return Row(installed, target, when {
            installed.isEmpty() -> Phase.Unavailable
            target != installed -> Phase.Available
            else -> Phase.Current
        })
    }

    @Synchronized
    fun check(app: DeckApp, selectedChannel: HarnessChannel): Boolean {
        if (busy(row(Item.Runtime).phase, row(Item.Plugin).phase, row(Item.Apk).phase)) return false
        val checkJob = PluginJob("").also { pluginJob = it }
        channel = selectedChannel
        val npm = HarnessNpmInstaller(app)
        val runtime = HarnessRuntime(app)
        for (item in Item.entries) {
            // An already downloaded APK can still be used after rechecking the npm versions.
            if (item == Item.Apk && row(item).phase.pendingInstall) continue
            rows[item] = Row(current = row(item).current, phase = Phase.Checking)
            scope.launch {
                val result = try {
                    when (item) {
                        Item.Runtime -> {
                            val active = runtime.activeIdentity
                            val latest = npm.resolveVersion(selectedChannel)
                            val current = active?.version == latest && active.channel == selectedChannel && runtime.reusableIdentity != null
                            Row(active?.version.orEmpty(), latest, if (current) Phase.Current else Phase.Available)
                        }
                        Item.Plugin -> awaitPlugin(checkJob)
                        Item.Apk -> {
                            app.updates.check(manual = true)
                            val result = app.updates.state.value
                            check(result.status == CheckStatus.Done) { "无法读取 Deck 发布信息" }
                            val release = result.update
                            synchronized(this@DeckUpdateCoordinator) { apkRelease = release }
                            val phase = when {
                                release == null -> Phase.Current
                                release.apkUrl == null || !app.apkUpdater.canSelfUpdate() -> Phase.Unavailable
                                else -> Phase.Available
                            }
                            val message = if (phase == Phase.Unavailable && release?.apkUrl != null)
                                app.getString(R.string.about_update_different_package) else ""
                            Row(BuildConfig.VERSION_NAME, release?.version ?: result.latest?.version.orEmpty(), phase, message)
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Row(current = row(item).current, phase = Phase.CheckFailed, message = errorText(app, failure))
                }
                save(item, result)
                if (item == Item.Runtime) tryOpenInstaller(app)
            }
        }
        return true
    }

    @Synchronized
    fun start(app: DeckApp, key: String): Boolean {
        val selectedChannel = channel ?: return false
        val requested = request(
            key,
            row(Item.Runtime).phase,
            row(Item.Plugin).phase,
            row(Item.Apk).phase,
        )
        if (requested.isEmpty()) return false
        if (Item.Apk in requested && row(Item.Apk).phase.pendingInstall &&
            Item.Plugin !in requested && Item.Runtime !in requested) {
            scope.launch { tryOpenInstaller(app, userRequested = true) }
            return true
        }
        val release = if (Item.Apk in requested) apkRelease ?: return false else null
        val previous = row(Item.Runtime)
        val runtime = Item.Runtime in requested
        if (runtime) rows[Item.Runtime] = previous.copy(phase = Phase.Downloading, received = 0, total = 0,
            message = if (Item.Plugin in requested) "等待插件更新完成" else "")
        val job = if (Item.Plugin in requested) {
            val plugin = row(Item.Plugin)
            rows[Item.Plugin] = plugin.copy(phase = Phase.Downloading, message = "正在更新 Android Use 插件")
            PluginJob(plugin.version).also { pluginJob = it }
        } else null
        // Finish the Remote request before replacing the process that owns it.
        scope.launch {
            if (job != null) {
                try {
                    save(Item.Plugin, awaitPlugin(job))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    change(Item.Plugin, Phase.Failed, pluginErrorText(failure.message))
                    if (runtime) change(Item.Runtime, Phase.Failed, "插件更新未完成，运行时尚未更新")
                    tryOpenInstaller(app)
                    return@launch
                }
            }
            if (runtime) installRuntime(app, selectedChannel, previous, job != null)
            else if (job != null) {
                restartHost(app)
                tryOpenInstaller(app)
            }
        }
        if (release != null) {
            rows[Item.Apk] = row(Item.Apk).copy(phase = Phase.Downloading, received = 0, total = 0, message = "")
            scope.launch { downloadApk(app, release) }
        }
        DeckUpdateService.start(app)
        return true
    }

    private suspend fun installRuntime(app: DeckApp, selectedChannel: HarnessChannel, previous: Row, pluginChanged: Boolean) {
        val item = Item.Runtime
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
            val replacingLock = HarnessRuntime(app).reusableIdentity == null
            val version = HarnessNpmInstaller(app).install(selectedChannel, previous.version, progress)
            if (pluginChanged || replacingLock || previous.current != version) restartHost(app)
            save(item, Row(current = version, version = version, phase = Phase.Done))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (pluginChanged) restartHost(app)
            change(item, Phase.Failed, errorText(app, failure))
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

    private suspend fun restartHost(app: DeckApp) {
        runCatching { WebShellHostKeeper.restart(app) }
            .onFailure { android.util.Log.w("DeckUpdates", "Could not restart DSH", it) }
    }

    /** 还有没有在跑的更新步骤；前台服务据此决定停不停。 */
    @Synchronized
    fun active(): Boolean = rows.values.any { it.phase.live }

    /** 通知栏用的一句话；没在跑时返回 null。percent < 0 表示总数还未知。 */
    @Synchronized
    fun summary(): UpdateSummary? {
        val item = Item.entries.firstOrNull { row(it).phase.live } ?: return null
        val state = row(item)
        val title = when (item) {
            Item.Runtime -> "正在更新 DSH 运行时"
            Item.Plugin -> "正在更新 Android Use 插件"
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
                if (!phase.pendingInstall || phase == Phase.Permission && !userRequested) return@synchronized null
                if (row(Item.Runtime).phase.live) {
                    change(Item.Apk, Phase.Waiting, "APK 已下载，等待运行时更新完成")
                    return@synchronized null
                }
                if (row(Item.Runtime).phase == Phase.Failed && !userRequested) {
                    change(Item.Apk, Phase.Permission, "运行时更新失败，重试或单独继续安装 APK")
                    return@synchronized null
                }
                if (row(Item.Plugin).phase.live) {
                    change(Item.Apk, Phase.Waiting, "APK 已下载，等待 Android Use 插件更新完成")
                    return@synchronized null
                }
                if (row(Item.Plugin).phase == Phase.Failed && !userRequested) {
                    change(Item.Apk, Phase.Permission, "Android Use 插件更新失败，重试或单独继续安装 APK")
                    return@synchronized null
                }
                val host = activity.get() ?: return@synchronized null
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
                    if (host == null || row(Item.Runtime).phase.live || row(Item.Plugin).phase.live) {
                        change(Item.Apk, Phase.Waiting, "APK 已下载，请返回 Deck 继续安装")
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
