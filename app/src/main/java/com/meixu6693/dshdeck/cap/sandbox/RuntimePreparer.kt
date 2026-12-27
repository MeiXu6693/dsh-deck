package com.meixu6693.dshdeck.cap.sandbox

import android.content.Context
import android.content.Intent
import android.util.Log
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus
import com.meixu6693.dshdeck.sandbox.SandboxService
import com.meixu6693.dshdeck.settings.FeatureFlags
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 首装运行环境的进度。percent 为 null 表示还不知道总量，界面用不确定进度条。
 * 软件包下载阶段只使用 guest 计划内归档/partial 的字节总数；无法确认分母时
 * receivedBytes/totalBytes 为空，percent 也为空。bytesPerSecond 是最近窗口速率。
 */
enum class RuntimeStage {
    INDEX,
    PROBE,
    FETCH,
    UNPACK,
    VERIFY,
}

data class RuntimeProgress(
    val percent: Int? = null,
    val mirror: String? = null,
    val receivedBytes: Long? = null,
    val packagesDone: Int? = null,
    val packagesTotal: Int? = null,
    val currentPackage: String? = null,
    val stage: RuntimeStage? = null,
    val totalBytes: Long? = null,
    val bytesPerSecond: Long? = null,
    val attempt: Int? = null,
    val retryReason: String? = null,
) {
    val fraction: Float? get() = percent?.let { it.coerceIn(0, 100) / 100f }
}

/** Only an explicit channel install may start a download. Other callers can join it. */
object RuntimePreparer {
    private const val TAG = "RuntimePreparer"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var job: Job? = null

    /** 当前准备进度；没有在准备时为 null。 */
    private val _progress = MutableStateFlow<RuntimeProgress?>(null)
    val progress: StateFlow<RuntimeProgress?> = _progress.asStateFlow()
    /** 正在进行的准备;没有为 null。 */
    val current: Job? get() = job?.takeIf { it.isActive }

    /** The channel installer is the only caller allowed to start a download. */
    @Synchronized
    internal fun prepare(context: Context): Job? {
        if (FeatureFlags.get(context).quitRequested()) return null
        current?.let { return it }
        val app = context.applicationContext
        val state = SandboxState.get(app)
        if (!state.networkAllowed) return null
        when (state.status.value) {
            is SandboxStatus.Unsupported, is SandboxStatus.Installing -> return null
            is SandboxStatus.Ready -> if (BundledRuntime.generation(SandboxDirs(app).root) != null) return null
            SandboxStatus.NotInstalled, is SandboxStatus.Broken -> Unit
        }
        val j = scope.launch {
            try {
                report(RuntimeProgress(percent = 0))
                RootfsInstaller.create(app).install { _, percent ->
                    report(RuntimeProgress(percent = percent.coerceIn(0, 100)))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "runtime preparation failed", e)
            } finally {
                _progress.value = null
            }
        }
        job = j
        // 前台服务让进程在准备期间不被回收,并显示中性通知;后台时系统不让启动前台服务,就只在进程里准备
        try {
            SandboxForeground.start(app)
        } catch (e: Exception) {
            Log.i(TAG, "preparing without the foreground notification: $e")
        }
        return j
    }

    /** 安装器、下载器和 apt 阶段共同更新这一份进度。 */
    internal fun report(progress: RuntimeProgress) {
        _progress.value = progress
    }

    /** 完全退出:取消解包并撤掉准备通知;进度文件仍由安装器按原子写入规则保留,下次打开可重新准备。 */
    @Synchronized
    fun stop(context: Context) {
        job?.cancel()
        job = null
        context.applicationContext.stopService(Intent(context.applicationContext, SandboxService::class.java))
    }
}
