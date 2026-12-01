package com.meixu6693.dshdeck.cap.phone.setup

import com.meixu6693.dshdeck.settings.DarkScreenMode
import android.app.NotificationManager
import android.content.Context
import com.meixu6693.dshdeck.cap.phone.a11y.ScreenAccessibility
import com.meixu6693.dshdeck.cap.phone.shell.HelperHub
import com.meixu6693.dshdeck.core.device.shell.HelperSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 真熄屏实际走哪条授权通道;优先级 Shizuku > root > 无线调试 > USB 助手。 */
enum class DarkScreenChannel { Shizuku, Root, Wireless, Usb, None }

/**
 * 任务期音量键熄屏的可用性:本机有哪些授权、当前助手从哪条通道来、能不能真熄屏、
 * 无障碍按键过滤是否真的开着。设置行和控制器都读这一份,不各自猜。
 */
data class DarkScreenAccess(
    val channel: DarkScreenChannel = DarkScreenChannel.None,
    val shellReady: Boolean = false,
    val canPowerOff: Boolean = false,
    val keyFilter: Boolean = false,
    val overlayPossible: Boolean = false,
    val notifications: Boolean = false,
) {
    /** 能接管音量键:无障碍在、按键过滤开着,并且有真熄屏或最低亮度透明浮层至少一种做法。 */
    val available: Boolean get() = keyFilter && (canPowerOff || overlayPossible)

    /** 当前设备是否支持用户选择的方案。 */
    fun supports(mode: DarkScreenMode): Boolean = keyFilter && when (mode) {
        DarkScreenMode.ScreenOff -> canPowerOff
        DarkScreenMode.Overlay -> overlayPossible
    }
}

/**
 * 探测本机的授权方式,随助手连接、Shizuku 授权、su 答复、无障碍重连自动更新。
 * 只读:不启动通道、不改任何设置;真正的启动仍由现有看门狗按 ShellTransport.Auto(Shizuku 优先)决定。
 */
class DarkScreenProbe(
    private val context: Context,
    private val hub: HelperHub,
    private val manager: BuiltinShellManager,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow(DarkScreenAccess())
    val state: StateFlow<DarkScreenAccess> = _state.asStateFlow()

    private data class Snapshot(
        val hasShell: Boolean,
        val source: HelperSource?,
        val suPresent: Boolean,
        val rootReady: Boolean,
        val a11y: ScreenAccessibility?,
    )

    init {
        scope.launch {
            combine(
                hub.shell,
                manager.shizuku.state,
                manager.root.state,
                ScreenAccessibility.instance,
            ) { shell, _, root, a11y ->
                Snapshot(
                    hasShell = shell != null,
                    source = hub.currentSource(),
                    suPresent = root.suPresent,
                    rootReady = manager.engine.rootStart,
                    a11y = a11y,
                )
            }
                .map { snap ->
                    // 旧版助手没有熄屏接口:不调它,直接按「只能最低亮度透明浮层」处理
                    val power = if (snap.hasShell && hub.currentApi() >= 2) withContext(Dispatchers.IO) {
                        runCatching { hub.shell.value?.displayPowerApi() }.getOrNull()
                    } else null
                    DarkScreenAccess(
                        channel = channelOf(snap),
                        shellReady = snap.hasShell,
                        canPowerOff = power == 1,
                        keyFilter = snap.a11y?.filtersKeys() == true,
                        overlayPossible = snap.a11y != null,
                        notifications = notificationsEnabled(),
                    )
                }
                .collect { _state.value = it }
        }
    }

    private fun channelOf(snap: Snapshot): DarkScreenChannel = when {
        !snap.hasShell -> DarkScreenChannel.None
        snap.source == HelperSource.Shizuku -> DarkScreenChannel.Shizuku
        snap.source == HelperSource.WirelessDebugging -> DarkScreenChannel.Wireless
        snap.suPresent && snap.rootReady -> DarkScreenChannel.Root
        else -> DarkScreenChannel.Usb
    }

    private fun notificationsEnabled(): Boolean =
        runCatching { context.getSystemService(NotificationManager::class.java).areNotificationsEnabled() }
            .getOrDefault(false)
}
