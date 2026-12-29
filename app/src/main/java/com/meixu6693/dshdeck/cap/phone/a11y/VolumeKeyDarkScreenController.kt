package com.meixu6693.dshdeck.cap.phone.a11y

import android.app.KeyguardManager
import android.content.Context
import android.content.SharedPreferences
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import android.view.KeyEvent
import android.view.ViewConfiguration
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.cap.phone.setup.DarkScreenAccess
import com.meixu6693.dshdeck.settings.FeatureFlags
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 全局音量键熄屏。
 *
 * 总开关打开时把本控制器挂到 [VolumeKeyDarkScreen] 端口上,按音量加/减在亮屏和熄屏之间切换;
 * 总开关关闭时立刻摘掉端口,不再处理音量键,音量键完全交回系统。没有任务在跑也能用。
 * 只有短按才接管为熄屏/亮屏;按住超过系统按键重复时限后仍按音量键调节音量。
 *
 * 有可用通道时优先物理熄屏;做不到时自动改用最低亮度的透明无障碍浮层。物理熄屏先记下系统
 * screen_off_timeout 并调成极大值,再调 SurfaceControl 关物理屏;遮罩模式显示带常亮的全屏透明浮层。
 * 再按任一音量键、关闭总开关、无障碍断开或进程被杀后的残留状态都走同一条恢复路径:
 * 亮屏 → 恢复原超时 → 拆浮层 → 清持久化。持久化 + 助手的 releaseAll 兜底,避免系统一直不睡。
 */
internal class VolumeKeyDarkScreenController(private val app: DeckApp) : VolumeKeyDarkScreen.Port {
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val lock = Mutex()
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var dark = false
    @Volatile private var listening = false
    private val presses = VolumePresses(
        longPressTimeout = ViewConfiguration.getKeyRepeatTimeout().toLong(),
        repeatDelay = ViewConfiguration.getKeyRepeatDelay().toLong(),
        schedule = { delay, action -> mainHandler.postDelayed(action, delay) },
    )
    private var retry: Job? = null
    private var overlay: MinimumBrightnessWindow? = null

    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        syncSwitch()
    }

    fun start() {
        app.getSharedPreferences(FeatureFlags.PREFS, Context.MODE_PRIVATE)
            .registerOnSharedPreferenceChangeListener(preferenceListener)
        syncSwitch()
        // 先把授权探测热起来,第一次按键时就能判断能不能接管
        runCatching { app.phone.darkScreenAccess }
        // 无障碍断了就没人收音量键了:先把屏和超时还回去
        io.launch {
            ScreenAccessibility.instance.collect { a11y ->
                if (a11y == null && (dark || prefs.getBoolean(KEY_ACTIVE, false))) {
                    lock.withLock { restoreLocked("accessibility-gone") }
                }
            }
        }
    }

    /** 总开关一变就挂上或摘掉端口;关掉后马上恢复屏和系统超时。 */
    internal fun syncSwitch() {
        val on = app.foreground.entered.value && FeatureFlags.get(app).volumeKeyDarkScreen()
        if (on == listening) return
        listening = on
        if (on) {
            VolumeKeyDarkScreen.port = this
            ScreenAccessibility.instance.value?.setKeyFilter(true)
            runCatching { app.phone.darkScreenAccess }
            // 开关打开时顺带让看门狗按 Shizuku 优先把助手拉起来,物理熄屏才能用
            runCatching { app.phone.shellManager.engine.need() }
        } else {
            presses.cancel()
            if (VolumeKeyDarkScreen.port === this) VolumeKeyDarkScreen.port = null
            ScreenAccessibility.instance.value?.setKeyFilter(false)
            io.launch { lock.withLock { restoreLocked("switch-off") } }
        }
    }

    override fun onVolumeKey(event: KeyEvent): Boolean =
        presses.handle(
            device = event.deviceId,
            key = event.keyCode,
            downTime = event.downTime,
            eventTime = event.eventTime,
            down = event.action == KeyEvent.ACTION_DOWN,
            repeat = event.repeatCount > 0,
            canceled = event.isCanceled,
            eligible = ::eligible,
            toggle = {
                io.launch {
                    lock.withLock {
                        if (dark) restoreLocked("volume-key") else if (eligible()) armLocked()
                    }
                }
            },
            volume = ::adjustVolume,
        )

    /** 长按音量键时不再熄屏/亮屏,按系统音量键盘的默认音频流逐次调节音量。 */
    private fun adjustVolume(keyCode: Int) {
        val direction = when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> AudioManager.ADJUST_RAISE
            KeyEvent.KEYCODE_VOLUME_DOWN -> AudioManager.ADJUST_LOWER
            else -> return
        }
        runCatching {
            app.getSystemService(AudioManager::class.java)
                ?.adjustSuggestedStreamVolume(direction, AudioManager.USE_DEFAULT_STREAM_TYPE, AudioManager.FLAG_SHOW_UI)
        }.onFailure { Log.w(TAG, "volume adjust failed: " + it.javaClass.simpleName) }
    }

    private fun eligible(): Boolean = listening &&
        ScreenAccessibility.instance.value != null &&
        VolumeKeyDarkScreenRules.takeOver(
            switchOn = FeatureFlags.get(app).volumeKeyDarkScreen(),
            screenUsable = screenUsable(),
            available = app.phone.darkScreenAccess.state.value.available,
            dark = dark,
        )

    private fun screenUsable(): Boolean = runCatching {
        val power = app.getSystemService(PowerManager::class.java)
        val keyguard = app.getSystemService(KeyguardManager::class.java)
        power.isInteractive && !keyguard.isDeviceLocked
    }.getOrDefault(false)

    private suspend fun armLocked() {
        if (dark || prefs.getBoolean(KEY_ACTIVE, false)) return
        val access = app.phone.darkScreenAccess.state.value
        if (!access.available) {
            Log.i(TAG, "dark screen unavailable: keyFilter=" + access.keyFilter + " shell=" + access.shellReady + " power=" + access.canPowerOff)
            return
        }
        if (access.canPowerOff && armScreenOffLocked(access)) return
        if (!eligible() || prefs.getBoolean(KEY_ACTIVE, false)) return
        if (showOverlay()) {
            dark = true
            if (!eligible()) { restoreLocked("state-changed"); return }
            Log.i(TAG, "minimum brightness via transparent overlay")
            return
        }
        Log.i(TAG, "dark screen could not be armed: physical=" + access.canPowerOff + " overlay=" + access.overlayPossible)
    }

    /** 物理熄屏;失败时撤销本次超时改动,让调用方还能走透明遮罩。 */
    private suspend fun armScreenOffLocked(access: DarkScreenAccess): Boolean {
        val original = readTimeout() ?: return false
        if (original <= 0) return false
        if (!persist(original)) return false
        if (!setShellRestore(original)) {
            restoreLocked("helper-record")
            return false
        }
        if ((original == MAX_TIMEOUT || writeTimeout(MAX_TIMEOUT)) && eligible() && setDisplayPower(false)) {
            dark = true
            if (!eligible()) { restoreLocked("state-changed"); return true }
            Log.i(TAG, "screen off via " + access.channel)
            return true
        }
        restoreLocked("arm-failed")
        return false
    }

    private suspend fun restoreLocked(reason: String) {
        hideOverlay()
        dark = false
        if (!prefs.getBoolean(KEY_ACTIVE, false)) return

        val awake = setDisplayPower(true)
        val original = prefs.getInt(KEY_ORIGINAL, -1)
        val current = readTimeout()
        val timeoutRestored = VolumeKeyDarkScreenRules.restoreTimeout(current, original, ::writeTimeout)
        if (awake && timeoutRestored && setShellRestore(-1) && clearPersist()) {
            Log.i(TAG, "dark screen restored ($reason)")
            return
        }
        Log.w(TAG, "restore pending ($reason): awake=$awake timeoutRestored=$timeoutRestored")
        if (retry?.isActive == true) return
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

    companion object {
        internal fun recoverIfNeeded(app: DeckApp) {
            if (app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ACTIVE, false)) {
                val controller = app.volumeKeyDarkScreen
                controller.io.launch { controller.restoreStale() }
            }
        }
        private const val TAG = "DeckDarkScreen"
        private const val PREFS = "dark_screen"
        private const val KEY_ORIGINAL = "original_timeout"
        private const val KEY_ACTIVE = "active"
        private const val MAX_TIMEOUT = 2_147_483_647
    }
}
