package com.meixu6693.dshdeck.task

import android.app.KeyguardManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.os.PowerManager
import android.util.Log
import android.view.KeyEvent
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.cap.phone.a11y.MinimumBrightnessWindow
import com.meixu6693.dshdeck.cap.phone.a11y.ScreenAccessibility
import com.meixu6693.dshdeck.cap.phone.a11y.VolumeKeyDarkScreen
import com.meixu6693.dshdeck.core.agent.TaskState
import com.meixu6693.dshdeck.settings.DarkScreenMode
import com.meixu6693.dshdeck.settings.FeatureFlags
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 任务运行期的音量键熄屏。
 *
 * 开关打开且有任务在 Running 时,按音量加/减(上下同效)在「亮屏」和「真熄屏」之间切换:
 * 先记下系统 screen_off_timeout 并调成极大值,再调 SurfaceControl 关物理屏;选择透明遮罩时
 * 显示最低亮度的全屏透明无障碍浮层(带常亮)。再按任一音量键亮屏并恢复原超时。
 *
 * 进入等待接管/回答/确认、锁屏、无障碍断开、服务销毁、进程被杀都走同一条恢复路径:
 * 亮屏 → 恢复原超时 → 拆浮层 → 清持久化。持久化 + 助手的 releaseAll 兜底,避免系统一直不睡。
 *
 * 只有本进程一份 TaskService,所以控制器是单实例;并行任务只记「有没有任务在跑」。
 */
internal class DarkScreen(private val service: TaskService) : VolumeKeyDarkScreen.Port {
    private val app get() = service.application as DeckApp
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs = service.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val lock = Mutex()

    @Volatile private var dark = false
    private val presses = VolumePresses()
    private var retry: Job? = null
    @Volatile private var closed = false
    private var overlay: MinimumBrightnessWindow? = null
    private val usedRuns: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())

    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        if (!closed && dark && !FeatureFlags.get(service).volumeKeyDarkScreen()) {
            io.launch { lock.withLock { restoreLocked("switch-off") } }
        }
    }

    fun start() {
        if (closed) return
        VolumeKeyDarkScreen.port = this
        // 先把授权探测热起来,第一次按键时就能判断能不能接管;开关开着时顺带让看门狗按 Shizuku 优先把助手拉起来
        runCatching { app.phone.darkScreenAccess }
        val flags = FeatureFlags.get(service)
        if (flags.volumeKeyDarkScreen() && flags.darkScreenMode() == DarkScreenMode.ScreenOff) runCatching { app.phone.shellManager.engine.need() }
        service.getSharedPreferences(FeatureFlags.PREFS, Context.MODE_PRIVATE)
            .registerOnSharedPreferenceChangeListener(preferenceListener)
        // 无障碍断了就没人收音量键了:先把屏和超时还回去
        io.launch {
            ScreenAccessibility.instance.collect { a11y ->
                if (a11y == null && (dark || prefs.getBoolean(KEY_ACTIVE, false))) {
                    lock.withLock { restoreLocked("accessibility-gone") }
                }
            }
        }
        // 进程上次被杀时可能还留着熄屏状态:等助手连上再把屏和超时还回去
        io.launch { restoreStale() }
    }

    fun close() {
        if (closed) return
        closed = true
        if (VolumeKeyDarkScreen.port === this) VolumeKeyDarkScreen.port = null
        runCatching {
            service.getSharedPreferences(FeatureFlags.PREFS, Context.MODE_PRIVATE)
                .unregisterOnSharedPreferenceChangeListener(preferenceListener)
        }
        // 用独立作用域收尾:服务的 scope 可能马上被取消
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            lock.withLock { restoreLocked("service-stop") }
        }
        io.cancel()
    }

    /** 这次任务运行期间用过熄屏:结束时要强制发结果通知。 */
    fun usedFor(run: TaskRun): Boolean = run.key in usedRuns

    /** 任务状态变化:跑着时记住它用过熄屏;进入等待用户就亮屏。 */
    fun onRunState(run: TaskRun, state: TaskState) {
        if (state is TaskState.Running) {
            if (dark) usedRuns.add(run.key)
            return
        }
        if (dark && (state is TaskState.WaitingTakeover || state is TaskState.WaitingInput ||
                state is TaskState.WaitingConfirmation || state is TaskState.Held)) {
            io.launch { lock.withLock { restoreLocked("waiting-user") } }
        }
    }

    fun onRunEnded(@Suppress("UNUSED_PARAMETER") run: TaskRun) {
        if (dark && service.screenControlRuns().isEmpty()) io.launch { lock.withLock { restoreLocked("task-ended") } }
    }

    private fun eligible(): Boolean = !closed && ScreenAccessibility.instance.value != null &&
        DarkScreenRules.takeOver(FeatureFlags.get(service).volumeKeyDarkScreen(), hasRunningRun(),
            screenUsable(), app.phone.darkScreenAccess.state.value.supports(FeatureFlags.get(service).darkScreenMode()), dark)

    override fun onVolumeKey(event: KeyEvent): Boolean =
        presses.handle(event.deviceId, event.keyCode, event.downTime, event.action == KeyEvent.ACTION_DOWN,
            event.repeatCount > 0, event.isCanceled, ::eligible) {
            io.launch {
                lock.withLock {
                    if (dark) restoreLocked("volume-key") else if (eligible()) armLocked()
                }
            }
        }

    private fun screenUsable(): Boolean = runCatching {
        val power = service.getSystemService(PowerManager::class.java)
        val keyguard = service.getSystemService(KeyguardManager::class.java)
        power.isInteractive && !keyguard.isDeviceLocked
    }.getOrDefault(false)

    private suspend fun armLocked() {
        if (dark || closed || prefs.getBoolean(KEY_ACTIVE, false)) return
        val access = app.phone.darkScreenAccess.state.value
        val mode = FeatureFlags.get(service).darkScreenMode()
        if (!access.supports(mode)) {
            Log.i(TAG, "dark screen unavailable: keyFilter=" + access.keyFilter + " shell=" + access.shellReady + " power=" + access.canPowerOff)
            return
        }
        if (mode == DarkScreenMode.ScreenOff) {
            val original = readTimeout()
            if (original != null && original > 0) {
                if (!persist(original)) return
                if (!setShellRestore(original)) {
                    restoreLocked("helper-record")
                    return
                }
                if ((original == MAX_TIMEOUT || writeTimeout(MAX_TIMEOUT)) && eligible() && setDisplayPower(false)) {
                    dark = true
                    if (!eligible()) { restoreLocked("task-changed"); return }
                    markRunningRuns()
                    Log.i(TAG, "screen off via " + access.channel)
                    return
                }
                // 关屏失败时撤销本次修改。
                restoreLocked("arm-failed")
            }
            return
        }
        if (eligible() && showOverlay()) {
            dark = true
            if (!eligible()) { restoreLocked("task-changed"); return }
            markRunningRuns()
            Log.i(TAG, "minimum brightness via transparent overlay")
        }
    }

    private suspend fun restoreLocked(reason: String) {
        hideOverlay()
        dark = false
        if (!prefs.getBoolean(KEY_ACTIVE, false)) return

        val awake = setDisplayPower(true)
        val original = prefs.getInt(KEY_ORIGINAL, -1)
        val current = readTimeout()
        val timeoutRestored = DarkScreenRules.restoreTimeout(current, original, ::writeTimeout)
        if (awake && timeoutRestored && setShellRestore(-1) && clearPersist()) {
            Log.i(TAG, "dark screen restored ($reason)")
            return
        }
        Log.w(TAG, "restore pending ($reason): awake=$awake timeoutRestored=$timeoutRestored")
        if (closed || retry?.isActive == true) return
        retry = io.launch {
            while (true) {
                delay(10_000)
                app.phone.hub.shell.filterNotNull().first()
                val pending = lock.withLock {
                    if (dark || !prefs.getBoolean(KEY_ACTIVE, false)) {
                        retry = null
                        return@withLock false
                    }
                    restoreLocked("retry")
                    prefs.getBoolean(KEY_ACTIVE, false).also { if (!it) retry = null }
                }
                if (!pending) break
            }
        }
    }

    private suspend fun restoreStale() {
        lock.withLock {
            if (!dark && prefs.getBoolean(KEY_ACTIVE, false)) restoreLocked("stale")
        }
    }

    /** 只有 Running 才接管音量键;等待用户接管/回答时音量键照常。 */
    private fun hasRunningRun(): Boolean = service.screenControlRuns().any { it.state.value is TaskState.Running }

    private fun markRunningRuns() {
        service.screenControlRuns().forEach { usedRuns.add(it.key) }
    }

    private fun persist(original: Int): Boolean =
        prefs.edit().putInt(KEY_ORIGINAL, original).putBoolean(KEY_ACTIVE, true).commit()

    private fun clearPersist(): Boolean =
        prefs.edit().remove(KEY_ORIGINAL).remove(KEY_ACTIVE).commit()

    private suspend fun readTimeout(): Int? {
        val result = runShell("settings get system screen_off_timeout") ?: return null
        if (result.getInt("exitCode", -1) != 0) return null
        return result.getString("output")?.trim()?.toIntOrNull()
    }

    private suspend fun writeTimeout(value: Int): Boolean {
        val result = runShell("settings put system screen_off_timeout " + value) ?: return false
        return result.getInt("exitCode", -1) == 0
    }

    private suspend fun runShell(command: String): Bundle? = withContext(Dispatchers.IO) {
        val shell = app.phone.hub.shell.value ?: return@withContext null
        runCatching { shell.runCommand(command) }.getOrNull()
    }

    private suspend fun setDisplayPower(on: Boolean): Boolean = withContext(Dispatchers.IO) {
        val shell = app.phone.hub.shell.value ?: return@withContext false
        runCatching { shell.setDisplayPower(on) }.getOrDefault(false)
    }

    private suspend fun setShellRestore(timeoutMs: Int): Boolean = withContext(Dispatchers.IO) {
        val shell = app.phone.hub.shell.value ?: return@withContext false
        runCatching { shell.setDisplayTimeoutRestore(timeoutMs) }.isSuccess
    }

    private suspend fun showOverlay(): Boolean = withContext(Dispatchers.Main.immediate) {
        val a11y = ScreenAccessibility.instance.value ?: return@withContext false
        val window = overlay ?: MinimumBrightnessWindow(a11y).also { overlay = it }
        window.show()
    }

    private suspend fun hideOverlay() = withContext(Dispatchers.Main.immediate) {
        overlay?.hide()
        overlay = null
    }

    private companion object {
        const val TAG = "DeckDarkScreen"
        const val PREFS = "dark_screen"
        const val KEY_ORIGINAL = "original_timeout"
        const val KEY_ACTIVE = "active"
        const val MAX_TIMEOUT = 2_147_483_647
    }
}
