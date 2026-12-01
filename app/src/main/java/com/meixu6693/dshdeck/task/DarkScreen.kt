package com.meixu6693.dshdeck.task

import android.app.KeyguardManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.os.PowerManager
import android.util.Log
import android.view.KeyEvent
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.cap.phone.a11y.BlackoutWindow
import com.meixu6693.dshdeck.cap.phone.a11y.ScreenAccessibility
import com.meixu6693.dshdeck.cap.phone.a11y.VolumeKeyDarkScreen
import com.meixu6693.dshdeck.core.agent.TaskState
import com.meixu6693.dshdeck.settings.FeatureFlags
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 任务运行期的音量键熄屏。
 *
 * 开关打开且有任务在 Running 时,按音量加/减(上下同效)在「亮屏」和「真熄屏」之间切换:
 * 先记下系统 screen_off_timeout 并调成极大值,再调 SurfaceControl 关物理屏;没有 Shizuku/root 时
 * 降级成全屏黑色无障碍浮层(带常亮)。再按任一音量键亮屏并恢复原超时。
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
    @Volatile private var truePower = false
    @Volatile private var closed = false
    private var overlay: BlackoutWindow? = null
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
        if (FeatureFlags.get(service).volumeKeyDarkScreen()) runCatching { app.phone.shellManager.engine.need() }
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
            lock.withLock { restoreLocked("service-stop", forceWake = true) }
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

    override fun onVolumeKey(keyCode: Int, action: Int): Boolean {
        if (closed) return false
        val switchOn = FeatureFlags.get(service).volumeKeyDarkScreen()
        if (!switchOn) {
            if (dark) io.launch { lock.withLock { restoreLocked("switch-off") } }
            return false
        }
        if (ScreenAccessibility.instance.value == null) return false
        // 没有可用授权时不要把音量键吞掉,让用户照常调音量
        val available = app.phone.darkScreenAccess.state.value.available
        if (!DarkScreenRules.takeOver(switchOn, hasRunningRun(), screenUsable(), available, dark)) return false
        if (action == KeyEvent.ACTION_UP) io.launch { lock.withLock { if (dark) restoreLocked("volume-key") else armLocked() } }
        // 按下和抬起都吞掉,免得同时把系统音量改了;只有抬起才真正切换
        return true
    }

    private fun screenUsable(): Boolean = runCatching {
        val power = service.getSystemService(PowerManager::class.java)
        val keyguard = service.getSystemService(KeyguardManager::class.java)
        power.isInteractive && !keyguard.isDeviceLocked
    }.getOrDefault(false)

    private suspend fun armLocked() {
        if (dark || closed) return
        val access = app.phone.darkScreenAccess.state.value
        if (!access.available) {
            Log.i(TAG, "dark screen unavailable: keyFilter=" + access.keyFilter + " shell=" + access.shellReady + " power=" + access.canPowerOff)
            return
        }
        if (access.canPowerOff) {
            val original = readTimeout()
            if (original != null && original > 0 && original < MAX_TIMEOUT) {
                persist(original)
                setShellRestore(original)
                if (writeTimeout(MAX_TIMEOUT) && setDisplayPower(false)) {
                    truePower = true
                    dark = true
                    markRunningRuns()
                    Log.i(TAG, "screen off via " + access.channel)
                    return
                }
                // 写超时成功但关屏失败:先把超时还回去,再走黑浮层
                writeTimeout(original)
                setShellRestore(-1)
                clearPersist()
            }
        }
        if (showOverlay()) {
            truePower = false
            dark = true
            markRunningRuns()
            Log.i(TAG, "dark screen via overlay")
        }
    }

    private suspend fun restoreLocked(reason: String, forceWake: Boolean = false) {
        val active = dark || prefs.getBoolean(KEY_ACTIVE, false)
        if (!active) {
            hideOverlay()
            return
        }
        if (forceWake || truePower) setDisplayPower(true)
        hideOverlay()
        val original = prefs.getInt(KEY_ORIGINAL, -1)
        if (original > 0) {
            val current = readTimeout()
            if (current == null) {
                // 助手暂时不在:保留持久化记录,屏先尽力点亮,过一会儿再试;下次启动也会补
                dark = false
                truePower = false
                Log.w(TAG, "restore deferred: helper unavailable")
                retryRestore(0)
                return
            }
            DarkScreenRules.timeoutToRestore(current, original, MAX_TIMEOUT)?.let { writeTimeout(it) }
        }
        setShellRestore(-1)
        clearPersist()
        truePower = false
        dark = false
        Log.i(TAG, "dark screen restored (" + reason + ")")
    }

    /** 助手暂时不在时的补恢复;最多试 6 次,每次都保留持久化记录。 */
    private fun retryRestore(attempt: Int) {
        if (closed || attempt >= 6) return
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            delay(10_000)
            if (closed) return@launch
            lock.withLock {
                restoreLocked("retry")
                if (!closed && prefs.getBoolean(KEY_ACTIVE, false)) retryRestore(attempt + 1)
            }
        }
    }

    private suspend fun restoreStale() {
        if (!prefs.getBoolean(KEY_ACTIVE, false)) return
        withTimeoutOrNull(120_000) { app.phone.hub.shell.filterNotNull().first() } ?: return
        lock.withLock { restoreLocked("stale", forceWake = true) }
    }

    /** 只有 Running 才接管音量键;等待用户接管/回答时音量键照常。 */
    private fun hasRunningRun(): Boolean = service.screenControlRuns().any { it.state.value is TaskState.Running }

    private fun markRunningRuns() {
        service.screenControlRuns().forEach { usedRuns.add(it.key) }
    }

    private fun persist(original: Int) {
        prefs.edit().putInt(KEY_ORIGINAL, original).putBoolean(KEY_ACTIVE, true).apply()
    }

    private fun clearPersist() {
        prefs.edit().remove(KEY_ORIGINAL).remove(KEY_ACTIVE).apply()
    }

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

    private suspend fun setShellRestore(timeoutMs: Int) {
        withContext(Dispatchers.IO) {
            runCatching { app.phone.hub.shell.value?.setDisplayTimeoutRestore(timeoutMs) }
        }
    }

    private suspend fun showOverlay(): Boolean = withContext(Dispatchers.Main.immediate) {
        val a11y = ScreenAccessibility.instance.value ?: return@withContext false
        val window = overlay ?: BlackoutWindow(a11y).also { overlay = it }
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
