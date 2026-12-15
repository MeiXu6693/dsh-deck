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

/** Only an explicit channel install may start a download. Other callers can join it. */
object RuntimePreparer {
    private const val TAG = "RuntimePreparer"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var job: Job? = null

    /** 解包进度（0..1）；没有在准备时为 null，启动页据此显示真实百分比。 */
    private val _progress = MutableStateFlow<Float?>(null)
    val progress: StateFlow<Float?> = _progress.asStateFlow()
    /** 这个进程里准备失败过:App 启动时不再自动重试,任务要用时([ensure] 的 retryFailed)才再试。 */
    @Volatile private var failed = false

    /** 正在进行的准备;没有为 null。 */
    val current: Job? get() = job?.takeIf { it.isActive }

    /** 需要准备就开始,返回这次准备(已在准备就返回那一个);不需要返回 null。 */
    @Synchronized
    fun ensure(context: Context, retryFailed: Boolean = false, allowDownload: Boolean = false): Job? {
        if (FeatureFlags.get(context).quitRequested()) return null
        current?.let { return it }
        val app = context.applicationContext
        val state = SandboxState.get(app)
        if (!allowDownload || !state.networkAllowed) return null
        if (!needsWork(state.status.value, state.installedVersion, BundledRuntime.VERSION, skipBroken = failed && !retryFailed)) return null
        val j = scope.launch {
            try {
                RootfsInstaller.create(app).install { _, percent ->
                    _progress.value = percent.coerceIn(0, 100) / 100f
                }
                failed = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed = true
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

    /** 完全退出:取消解包并撤掉准备通知;进度文件仍由安装器按原子写入规则保留,下次打开可重新准备。 */
    @Synchronized
    fun stop(context: Context) {
        job?.cancel()
        job = null
        context.applicationContext.stopService(Intent(context.applicationContext, SandboxService::class.java))
    }

    /** 要不要准备:没装、装了旧版本(Deck 升级了)、出过错(除非 [skipBroken])。不支持或正在进行的不动。 */
    internal fun needsWork(status: SandboxStatus, installed: String?, bundled: String, skipBroken: Boolean): Boolean = when (status) {
        is SandboxStatus.Unsupported, is SandboxStatus.Installing -> false
        is SandboxStatus.Ready -> installed != bundled && installed != BundledRuntime.LEGACY_VERSION
        SandboxStatus.NotInstalled -> true
        is SandboxStatus.Broken -> !skipBroken
    }
}
