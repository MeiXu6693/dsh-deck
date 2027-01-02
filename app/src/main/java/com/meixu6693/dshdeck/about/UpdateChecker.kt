package com.meixu6693.dshdeck.about

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import com.meixu6693.dshdeck.core.net.NetProxy
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/** 手动检查更新这一次的结果;自动检查不改它(失败时不打扰)。 */
enum class CheckStatus { Idle, Checking, Done, Failed }

/**
 * 检查更新的状态。[latest] 是最近一次查到的版本(更新记录用),[update] 是比当前新的那个(有它才有红点)。
 * [manualRounds] 每完成一次手动检查加一,页面据此给出「已是最新」「连不上」之类的提示。
 */
data class UpdateState(
    val latest: ReleaseInfo? = null,
    val update: ReleaseInfo? = null,
    val status: CheckStatus = CheckStatus.Idle,
    val manualRounds: Int = 0,
) {
    val hasUpdate: Boolean get() = update != null
}

/**
 * 每次打开 App 都自动查一次,只挡住连着来的:离上次自动检查不到 [MIN_GAP_MS](来回切几下、旋转屏幕)不再查。
 * 上次时间比现在还晚(改过系统时间)也算到期。
 */
object UpdateSchedule {
    const val MIN_GAP_MS = 2 * 60 * 1000L

    fun due(lastAttempt: Long?, now: Long): Boolean = lastAttempt == null || now - lastAttempt >= MIN_GAP_MS || now < lastAttempt
}

/**
 * 检查更新,没有自己的服务器:直连 GitHub 发布页接口,开了镜像时也按用户的顺序问镜像;
 * 连不上、限流、读不懂都算这次没查到。镜像不支持 API 时退到发布页取 tag 和附件信息。
 * 查到的版本和上次自动检查的时间存在 [file],App 重开后红点还在;装了新版后当前版本不再落后,红点自然消失。
 * 这里只检查版本；用户主动下载、安装由 [ApkUpdater] 处理。
 */
class UpdateChecker(
    private val file: File,
    private val currentVersion: String,
    private val client: OkHttpClient = defaultClient(),
    private val releaseApi: String = DeckLinks.LATEST_RELEASE_API,
    private val releasesUrl: String = DeckLinks.RELEASES,
    /** 当前的镜像设置;每次检查取一次,用户在检查途中改了顺序也不影响这一次。 */
    private val mirrorSettings: () -> MirrorSettings = { MirrorSettings.OFF },
    private val now: () -> Long = System::currentTimeMillis,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    /** 设备未报告 arm64 时，只显示发布页。 */
    private val deviceAbis: List<String> = emptyList(),
    /** dev 包看 GitHub 预发布里的开发通道;正式包仍只问稳定版。 */
    private val devChannel: Boolean = false,
    private val devReleaseApi: String = DeckLinks.DEV_RELEASES_API,
    private val variant: ApkVariant = ApkVariant.Standard,
) {
    private val _state = MutableStateFlow(UpdateState())
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val mutex = Mutex()
    private var lastAttempt: Long? = null
    private var loaded = false
    // 记录当前结果的来源，跨重启也不能把镜像摘要当作官方摘要。
    private var latestOfficial = false

    /** 每次打开 App 时调:到期就在后台查一次,失败不吭声。 */
    fun autoCheckInBackground() = scope.launch { autoCheck() }

    /** 用户点了「检查更新」。 */
    fun checkInBackground() {
        scope.launch { check(manual = true) }
    }

    /** 读出存着的结果(只读一次),红点不用等联网。 */
    suspend fun load() = mutex.withLock { loadLocked() }

    /**
     * 到期就查一次,返回这次有没有真的去查。开查前先记下这次的时间:同时进来的第二次(查还没完)看到的是刚记的时间,
     * 不会再查一遍。
     */
    suspend fun autoCheck(): Boolean {
        val due = mutex.withLock {
            loadLocked()
            UpdateSchedule.due(lastAttempt, now()).also { if (it) lastAttempt = now() }
        }
        if (due) check(manual = false)
        return due
    }

    suspend fun check(manual: Boolean) {
        mutex.withLock {
            loadLocked()
            if (manual) _state.update { it.copy(status = CheckStatus.Checking) }
            var foundAny = false
            var officialFound = false
            var manualCompleted = false
            fun completeManual(status: CheckStatus) {
                if (manual && !manualCompleted) {
                    manualCompleted = true
                    _state.update { it.copy(status = status, manualRounds = it.manualRounds + 1) }
                }
            }
            try {
                fetchLatest(mirrorSettings(), variant) { found, official ->
                    foundAny = true
                    // 一个来源的附件、摘要和说明作为整体。官方结果可以撤回或更正同一版。
                    val previous = _state.value.latest
                    val comparison = previous?.let { AppVersion.compare(found.version, it.version) } ?: 1
                    val fillsMissing = comparison == 0 && !latestOfficial && previous?.apkUrl == null && found.apkUrl != null
                    if (official || (!officialFound && (comparison > 0 || fillsMissing))) {
                        officialFound = official
                        latestOfficial = official
                        _state.update { it.withLatest(found) }
                    }
                    if (_state.value.hasUpdate) completeManual(CheckStatus.Done)
                    save()
                }
                completeManual(if (foundAny) CheckStatus.Done else CheckStatus.Failed)
            } finally {
                // 取消检查也要清除手动等待状态，避免界面一直转圈。
                completeManual(if (foundAny) CheckStatus.Done else CheckStatus.Failed)
                save()
            }
        }
    }

    /** Explicit switch only. Never publish this result to daily checks or their on-disk cache. */
    internal suspend fun compatibilityRelease(): ReleaseInfo? {
        if (variant != ApkVariant.Standard) return null
        var best: ReleaseInfo? = null
        var authoritative = false
        fetchLatest(mirrorSettings(), ApkVariant.Gecko) { found, official ->
            val previous = best
            if (official || !authoritative && (previous == null || AppVersion.isNewer(found.version, previous.version) ||
                found.version == previous.version && previous.apkUrl == null)) {
                best = found
                authoritative = official
            }
        }
        return best?.takeIf { it.version == currentVersion || AppVersion.isNewer(it.version, currentVersion) }
    }

    /** 各来源并行查询，结果按到达顺序交给同一个协程处理。 */
    private suspend fun fetchLatest(settings: MirrorSettings, target: ApkVariant,
                                    onResult: (ReleaseInfo, Boolean) -> Unit) = coroutineScope {
        val sources = MirrorRoute.githubPrefixes(settings)
        val results = Channel<Pair<ReleaseInfo?, Boolean>>(sources.size)
        sources.forEach { source ->
            launch(Dispatchers.IO) {
                val found = withTimeoutOrNull(PROBE_TIMEOUT_MS) {
                    try {
                        UpdateProbe.fetch(
                            client, source,
                            if (devChannel) devReleaseApi else releaseApi,
                            releasesUrl, deviceAbis, "Deck/$currentVersion",
                            dev = devChannel,
                            variant = target,
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                }
                results.send(found to source.isEmpty())
            }
        }
        repeat(sources.size) {
            val (found, official) = results.receive()
            if (found != null) onResult(found, official)
        }
    }

    private fun UpdateState.withLatest(r: ReleaseInfo?): UpdateState =
        copy(latest = r, update = r?.takeIf { AppVersion.isNewer(it.version, currentVersion) })

    @Serializable
    private data class CachedCheck(val lastAttempt: Long?, val latest: ReleaseInfo?, val latestOfficial: Boolean)

    private fun loadLocked() {
        if (loaded) return
        loaded = true
        val record = runCatching { Json.decodeFromString<CachedCheck>(file.readText()) }.getOrNull() ?: return
        if (record.latest != null && record.latest.variant != variant) return
        lastAttempt = record.lastAttempt
        latestOfficial = record.latestOfficial
        _state.update { it.withLatest(record.latest) }
    }

    private fun save() {
        val text = Json.encodeToString(CachedCheck(lastAttempt, _state.value.latest, latestOfficial))
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(file)) {
                file.writeText(text)
                tmp.delete()
            }
        }
    }

    companion object {
        /** 一个来源最多花这么久(镜像可能要走「API → 发布页 → 附件页」三次请求);各路并行,不会叠加。 */
        private const val PROBE_TIMEOUT_MS = 12_000L

        /** 有的网络连 GitHub 时快时慢:超时放短,失败就换备用来源。走设置 › 网络代理和更新镜像。 */
        fun defaultClient(): OkHttpClient = NetProxy.shared.client(OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS))
    }
}
