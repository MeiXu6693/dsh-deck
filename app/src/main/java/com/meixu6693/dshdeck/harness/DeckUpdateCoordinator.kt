package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.about.ApkRejected
import com.meixu6693.dshdeck.about.CheckStatus
import com.meixu6693.dshdeck.about.DownloadPhase
import com.meixu6693.dshdeck.about.MirrorRoute
import com.meixu6693.dshdeck.about.ReleaseInfo
import com.meixu6693.dshdeck.webshell.WebShellActivity
import com.meixu6693.dshdeck.webshell.WebShellHostKeeper
import java.lang.ref.WeakReference
import java.time.LocalDate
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
        Idle, Checking, CheckFailed, Verify, Pending, Unsupported, Current, Unavailable, Available, Downloading,
        Applying, Done, Failed, Waiting, Permission, Opening, Install;

        val live get() = this == Checking || this == Downloading || this == Applying
        val pendingInstall get() = this == Waiting || this == Permission
        val downloadable get() = this == Available || this == Failed
    }

    internal data class Row(
        val current: String = "",
        val version: String = "",
        val phase: Phase = Phase.Idle,
        val message: String = "",
        val received: Long = 0,
        val total: Long = 0,
        val digest: String = "",
        val selection: String = "",
        val retryCheck: Boolean = false,
    ) {
        fun snapshot(): JSONObject = JSONObject()
            .put("current", current)
            .put("version", version)
            .put("phase", phase.name.lowercase())
            .put("message", message)
            .put("received", received)
            .put("total", total)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val rows = Item.entries.associateWith { Row() }.toMutableMap()
    private var channel: HarnessChannel? = null
    private var originalChannel: HarnessChannel? = null
    private var apkRelease: ReleaseInfo? = null
    private var activity = WeakReference<WebShellActivity>(null)
    private var dailyChecking = false
    private var dailyReady = false
    private var attemptedThisVisit: String? = null
    private var dailyAction: String? = null

    @Synchronized
    fun snapshot(): JSONObject = JSONObject()
        .put("channel", channel?.tag.orEmpty())
        .put("rows", JSONObject().apply {
            for ((item, row) in rows) {
                put(item.key, row.snapshot())
            }
        })

    private fun busy(runtime: Phase, plugin: Phase, apk: Phase) =
        runtime.live || plugin.live || apk.live || apk == Phase.Opening || apk == Phase.Install

    /** Decide from the current rows under the same lock that starts the jobs. */
    internal fun request(key: String, runtime: Phase, plugin: Phase, apk: Phase): Set<Item> {
        if (busy(runtime, plugin, apk)) return emptySet()
        // Offer confirmed updates independently. Changing the live plugin invalidates the runtime check.
        if (key == "daily") return buildSet {
            if (plugin == Phase.Available) add(Item.Plugin)
            else if (runtime == Phase.Available) add(Item.Runtime)
            if (apk == Phase.Available) add(Item.Apk)
        }
        if (key == "all" && listOf(runtime, plugin, apk).any {
                it == Phase.CheckFailed || it == Phase.Idle
            }) return emptySet()
        // updateBundle writes the live profile. Two independent writes cannot form one activation.
        if (key == "all" && runtime.downloadable && plugin.downloadable) return emptySet()
        return buildSet {
            if ((key == "all" || key == Item.Runtime.key) && runtime.downloadable ||
                key == Item.Runtime.key && runtime == Phase.Verify) add(Item.Runtime)
            if ((key == "all" || key == Item.Plugin.key) && plugin.downloadable) add(Item.Plugin)
            if (key == Item.Apk.key && (apk.downloadable || apk.pendingInstall) ||
                key == "all" && apk.downloadable) add(Item.Apk)
        }
    }

    // Bridge calls the same pluginManager Remote as DSH's plugin page. A page
    // can claim a job only once. A late reply cannot complete a newer request.
    private class PluginJob(val target: String, val from: String = "") {
        val id = java.util.UUID.randomUUID().toString()
        var ready = target.isEmpty()
        var claimed = false
        val reply = CompletableDeferred<JSONObject>()
    }
    private var pluginJob: PluginJob? = null

    @Synchronized
    fun takePluginJob(): String? {
        val job = pluginJob ?: return null
        if (job.claimed) return null
        if (!job.ready) return JSONObject().put("waiting", true).toString()
        job.claimed = true
        return JSONObject().put("id", job.id).put("target", job.target).put("from", job.from).toString()
    }

    @Synchronized
    fun finishPluginJob(id: String, json: String): Boolean {
        val job = pluginJob ?: return false
        if (!job.claimed || id != job.id || json.length > 4096) return false
        val result = runCatching { JSONObject(json) }.getOrNull() ?: return false
        return job.reply.complete(result)
    }

    private fun checked(row: Row, verdict: RuntimeCompatibility.Verdict): Row {
        if (verdict.status == "verify") return row.copy(phase = Phase.Verify, message = verdict.message)
        if (verdict.allowed) return row
        val phase = when (verdict.status) {
            "pending", "patch", "reader", "module" -> Phase.Pending
            "host", "node" -> Phase.Unsupported
            else -> Phase.CheckFailed
        }
        return row.copy(phase = phase, message = verdict.message)
    }

    private suspend fun checkPlugin(app: DeckApp, row: Row): Row {
        val active = checkNotNull(HarnessRuntime(app).selection)
        val artifact = if (row.current != row.version) DshRegistry(app).bridgeArtifact(row.version) else null
        val verdict = RuntimeCompatibility(app).inspect(active.root, active.identity.version,
            from = row.current, target = row.version, artifact = artifact)
        check(HarnessRuntime(app).selection == active) { "运行环境已变化，请重新检查" }
        if (verdict.status == "disabled") return row.copy(phase = Phase.Unavailable, message = "Android Use 已停用")
        return checked(row.copy(digest = artifact?.digest.orEmpty(), selection = active.id), verdict)
    }

    private suspend fun awaitPlugin(job: PluginJob): Row {
        val timeout = if (job.target.isEmpty()) 180_000L else 900_000L
        val response = try {
            withTimeoutOrNull(5_000L) { job.reply.await() } ?: run {
                if (!synchronized(this) { job.claimed }) {
                    check(job.target.isEmpty()) { "插件请求未被接收，请先更新 Android Use 组合包" }
                    return Row(phase = Phase.Unavailable, retryCheck = true, message = "请先在 DSH 插件页更新 Android Use 组合包并重启")
                }
                withTimeoutOrNull(timeout) { job.reply.await() } ?: error("插件请求超时，请在插件页确认结果")
            }
        } finally {
            synchronized(this) { if (pluginJob === job) pluginJob = null }
        }
        if (job.target.isEmpty() && response.optBoolean("unavailable")) {
            return Row(phase = Phase.Unavailable, retryCheck = true, message = "DSH 插件管理器尚未就绪，请稍后重新检查")
        }
        check(response.optBoolean("ok")) { pluginErrorText(response.optString("error")) }
        if (response.optBoolean("disabled")) return Row(phase = Phase.Unavailable, message = when (response.optString("reason")) {
            "missing" -> "请在 DSH 插件页安装 Android Use。"
            "disabled" -> "请在 DSH 插件页启用 Android Use。"
            else -> "请在 DSH 插件页检查 Android Use 是否已安装并启用。"
        })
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
    fun dailySnapshot(settings: HarnessSettings): JSONObject {
        val history = settings.dailyUpdate
        return JSONObject().put("checking", dailyChecking)
            .put("checkedAt", history.checkedAt)
            .put("result", history.result?.name?.lowercase().orEmpty())
    }

    @Synchronized
    fun setDailyUpdates(app: DeckApp, enabled: Boolean) {
        val settings = HarnessSettings(app)
        settings.dailyUpdates = enabled
        if (!enabled) {
            dailyChecking = false
            clearReminder(settings)
        }
    }

    private fun clearReminder(settings: HarnessSettings) {
        val history = settings.dailyUpdate
        if (history.result?.offer == true) {
            settings.dailyUpdate = history.copy(dismissedDay = LocalDate.now().toString())
        }
        dailyReady = false
        dailyAction = null
    }

    @Synchronized
    fun dismissDailyUpdates(host: WebShellActivity, action: String): Boolean {
        if (activity.get() !== host || action != dailyAction) return false
        clearReminder(HarnessSettings(host))
        return true
    }

    /** The voice assistant can keep the WebView running even when the user cannot see it. */
    @Synchronized
    fun dailyUpdates(host: WebShellActivity): String? {
        if (activity.get() !== host || !host.dailyUpdatesVisible) return null
        val app = host.application as DeckApp
        val settings = HarnessSettings(app)
        if (!settings.dailyUpdates) return null
        val today = LocalDate.now().toString()
        if (dailyChecking) {
            attemptedThisVisit = today
            return "checking"
        }
        val step = settings.dailyUpdate.next(
            today, attempted = attemptedThisVisit == today, ready = dailyReady, offered = dailyAction != null,
        )
        when (step) {
            DailyUpdate.Step.None -> return null
            DailyUpdate.Step.Check -> {
                val selected = HarnessRuntime(app).activeIdentity?.channel ?: return null
                if (!check(app, selected)) return null
                dailyChecking = true
                attemptedThisVisit = today
                android.util.Log.i("DeckUpdates", "Daily check started")
                return "checking"
            }
            DailyUpdate.Step.Offer -> {
                val items = request("daily", row(Item.Runtime).phase, row(Item.Plugin).phase, row(Item.Apk).phase)
                if (items.isEmpty()) return null
                dailyAction = "daily-" + java.util.UUID.randomUUID()
                return snapshot().put("action", dailyAction).toString()
            }
        }
    }

    // Finish under the same lock as check() even if the WebView was hidden before the final reply.
    @Synchronized
    private fun saveCheck(app: DeckApp, item: Item, result: Row) {
        rows[item] = result
        if (!dailyChecking || rows.values.any { it.phase == Phase.Checking }) return
        dailyChecking = false
        val settings = HarnessSettings(app)
        val history = settings.dailyUpdate.finished(rows.values, System.currentTimeMillis(), LocalDate.now().toString())
        settings.dailyUpdate = history
        dailyReady = history.result?.offer == true
        android.util.Log.i("DeckUpdates", "Daily check finished: ${history.result}")
    }

    @Synchronized
    fun check(app: DeckApp, selectedChannel: HarnessChannel): Boolean {
        if (busy(row(Item.Runtime).phase, row(Item.Plugin).phase, row(Item.Apk).phase)) return false
        dailyReady = false
        dailyAction = null
        val checkJob = PluginJob("").also { pluginJob = it }
        originalChannel = HarnessSettings(app).updateChannel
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
                            val selection = checkNotNull(runtime.selection)
                            val active = selection.identity
                            val latest = npm.resolveVersion(selectedChannel)
                            val current = active.version == latest && active.channel == selectedChannel && runtime.reusableIdentity != null
                            val verdict = RuntimeCompatibility(app).inspect(selection.root, latest, preview = true)
                            check(runtime.selection == selection) { "运行环境已变化，请重新检查" }
                            val digest = if (!current && verdict.allowed) DshRegistry(app).dshIntegrity(latest) else ""
                            checked(Row(active.version, latest, if (current) Phase.Current else Phase.Available,
                                digest = digest, selection = selection.id), verdict)
                        }
                        Item.Plugin -> awaitPlugin(checkJob).let {
                            if (it.phase == Phase.Unavailable) it else checkPlugin(app, it)
                        }
                        Item.Apk -> {
                            val (apk, release) = checkApk(app)
                            synchronized(this@DeckUpdateCoordinator) { apkRelease = release }
                            apk
                        }
                    }
                } catch (cancelled: CancellationException) {
                    saveCheck(app, item, Row(current = row(item).current, phase = Phase.CheckFailed))
                    throw cancelled
                } catch (failure: Exception) {
                    Row(current = row(item).current, phase = Phase.CheckFailed, message = errorText(app, failure))
                }
                saveCheck(app, item, result)
                if (item == Item.Runtime) tryOpenInstaller(app)
            }
        }
        return true
    }

    @Synchronized
    fun start(app: DeckApp, key: String): Boolean {
        val selectedChannel = channel ?: return false
        if (key == "daily") return false
        val requested = request(
            if (key == dailyAction) "daily" else key,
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
        if (key == dailyAction) clearReminder(HarnessSettings(app))
        else {
            dailyReady = false
            dailyAction = null
        }
        val previous = row(Item.Runtime)
        val runtime = Item.Runtime in requested
        if (runtime) rows[Item.Runtime] = previous.copy(phase = Phase.Downloading, received = 0, total = 0)
        val plugin = row(Item.Plugin)
        val job = if (Item.Plugin in requested) {
            rows[Item.Plugin] = plugin.copy(phase = Phase.Downloading, message = "正在复核 Android Use 组合包")
            PluginJob(plugin.version, plugin.current).also { pluginJob = it }
        } else null
        scope.launch {
            if (job != null) {
                try {
                    val confirmed = checkPlugin(app, plugin)
                    check(confirmed == plugin && HarnessSettings(app).updateChannel == originalChannel) {
                        confirmed.message.ifBlank { "组件或通道已变化，请重新检查" }
                    }
                    synchronized(this@DeckUpdateCoordinator) { job.ready = true }
                    val installed = awaitPlugin(job)
                    try {
                        save(Item.Plugin, checkPlugin(app, installed))
                    } finally {
                        restartHost(app)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    // The manager may have committed before its reply was lost. Require a new listing.
                    change(Item.Plugin, Phase.CheckFailed, pluginErrorText(failure.message))
                } finally {
                    synchronized(this@DeckUpdateCoordinator) { if (pluginJob === job) pluginJob = null }
                }
                tryOpenInstaller(app)
            } else if (runtime) installRuntime(app, selectedChannel, previous)
        }
        if (release != null) {
            rows[Item.Apk] = row(Item.Apk).copy(phase = Phase.Downloading, received = 0, total = 0, message = "")
            scope.launch { downloadApk(app, release) }
        }
        DeckUpdateService.start(app)
        return true
    }

    /** Metadata and archive counts include cache hits. npm does not give a total during resolution. */
    internal fun dependencyProgress(counts: NpmInstallProgress): String {
        val source = when (counts.registry) {
            MirrorRoute.NPM_OFFICIAL -> "npm 官方源"
            MirrorRoute.NPM_MIRROR -> "npm 镜像"
            else -> return "正在准备依赖信息"
        }
        val route = when (counts.retryCode) {
            null -> source
            "ETARGET", "E404", "ENOVERSIONS" -> "未找到所需版本，已切换至 $source"
            "ERESOLVE" -> "依赖冲突，已切换至 $source"
            else -> "已切换至 $source"
        }
        val progress = when {
            counts.expected > 0 -> "已解包 ${counts.unpacked}/${counts.expected} 个包"
            counts.archives > 0 -> "已获取 ${counts.metadata} 项依赖信息、${counts.archives} 个归档"
            counts.metadata > 0 -> "已获取 ${counts.metadata} 项依赖信息"
            else -> "正在查询依赖信息"
        }
        return "$route · $progress"
    }

    private suspend fun installRuntime(app: DeckApp, selectedChannel: HarnessChannel, previous: Row) {
        val item = Item.Runtime
        try {
            val progress: (HarnessNpmInstaller.Phase, NpmInstallProgress) -> Unit = { phase, counts ->
                // 有总包数就按已解包的个数走百分比；没有就退回计数文案（不确定态）。
                val sized = counts.expected > 0
                val message = when (phase) {
                    HarnessNpmInstaller.Phase.Preparing -> "正在准备本地运行环境"
                    HarnessNpmInstaller.Phase.Installing -> dependencyProgress(counts)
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
            check(HarnessRuntime(app).selection?.id == previous.selection &&
                HarnessSettings(app).updateChannel == originalChannel) { "运行环境或通道已变化，请重新检查" }
            val replacingLock = HarnessRuntime(app).reusableIdentity == null
            val version = HarnessNpmInstaller(app).install(selectedChannel, previous.version, previous.digest, progress)
            if (replacingLock || previous.current != version) restartHost(app)
            save(item, Row(current = version, version = version, phase = Phase.Done))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (failure is RuntimeCompatibility.Rejected) save(item, checked(previous, failure.verdict))
            else change(item, Phase.CheckFailed, errorText(app, failure))
        }
        tryOpenInstaller(app)
    }

    // Shared with the per-page Remote session. Release URLs never come from Web content.
    internal suspend fun checkApk(app: DeckApp): Pair<Row, ReleaseInfo?> {
        app.updates.check(manual = true)
        val result = app.updates.state.value
        check(result.status == CheckStatus.Done) { "无法读取 Deck 发布信息" }
        val release = result.update
        val phase = when {
            release == null -> Phase.Current
            release.apkUrl == null || !app.apkUpdater.canSelfUpdate() -> Phase.Unavailable
            else -> Phase.Available
        }
        val message = if (phase == Phase.Unavailable && release?.apkUrl != null)
            app.getString(R.string.about_update_different_package) else ""
        return Row(BuildConfig.VERSION_NAME, release?.version ?: BuildConfig.VERSION_NAME, phase, message) to release
    }

    internal suspend fun fetchApk(app: DeckApp, release: ReleaseInfo, progress: suspend (Long, Long, String) -> Unit) {
        app.apkUpdater.download(release)
        while (true) {
            val state = app.apkUpdater.state(release)
            val detail = when (state.phase) {
                DownloadPhase.Ready -> return
                DownloadPhase.Failed, DownloadPhase.Idle -> error("APK 下载失败")
                DownloadPhase.Paused -> "系统已暂停下载，等待网络"
                DownloadPhase.Downloading -> state.detail
            }
            progress(state.bytes, state.total, detail)
            delay(700)
        }
    }

    private suspend fun downloadApk(app: DeckApp, release: ReleaseInfo) {
        try {
            fetchApk(app, release) { bytes, total, detail ->
                change(Item.Apk, Phase.Downloading, detail, received = bytes, total = total)
            }
            change(Item.Apk, Phase.Waiting)
            tryOpenInstaller(app)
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
        if (activity.get() !== context) return
        activity.clear()
        attemptedThisVisit = null
        dailyAction = null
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
                if (row(Item.Runtime).phase in setOf(Phase.Failed, Phase.CheckFailed) && !userRequested) {
                    change(Item.Apk, Phase.Permission, "运行时更新失败，重试或单独继续安装 APK")
                    return@synchronized null
                }
                if (row(Item.Plugin).phase.live) {
                    change(Item.Apk, Phase.Waiting, "APK 已下载，等待 Android Use 插件更新完成")
                    return@synchronized null
                }
                if (row(Item.Plugin).phase in setOf(Phase.Failed, Phase.CheckFailed) && !userRequested) {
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
        RuntimeInstallFailure.hintFor(failure)?.let {
            val code = (failure as? RuntimeInstallFailure)?.npmCode
            return app.getString(it) + if (code != null) " (npm $code)" else ""
        }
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
