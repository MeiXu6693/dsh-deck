package com.meixu6693.dshdeck.core.device.shell

/**
 * 手机内置助手走哪条通道启动。
 * [Auto] 优先用可用的 Shizuku,不行时按原有 root / 无线调试兜底;
 * [WirelessDebugging] 只用已配对的无线调试;
 * [Shizuku] 只走 Shizuku,绝不回落到 root 或无线调试。
 */
enum class ShellTransport {
    Auto,
    WirelessDebugging,
    Shizuku;

    fun accepts(source: HelperSource): Boolean = when (this) {
        Auto -> true
        WirelessDebugging -> source == HelperSource.WirelessDebugging
        Shizuku -> source == HelperSource.Shizuku
    }

    companion object {
        fun parse(raw: String?): ShellTransport {
            val normalized = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return Auto
            return entries.firstOrNull { it.name.equals(normalized, ignoreCase = true) } ?: Auto
        }
    }
}

/** 助手的实际来源。旧版交接与 USB、root 启动只在自动模式可用。 */
enum class HelperSource { Legacy, WirelessDebugging, Shizuku, Root }

/** 平台上看到的 Shizuku 状态:有没有装、服务跑没跑、有没有给 Deck 授权。 */
data class ShizukuPlatformState(
    val installed: Boolean = false,
    val running: Boolean = false,
    val permissionGranted: Boolean = false,
) {
    val ready: Boolean get() = installed && running && permissionGranted

    fun failure(): BuiltinShellFailure = when {
        !installed -> BuiltinShellFailure.ShizukuNotInstalled
        !running -> BuiltinShellFailure.ShizukuNotRunning
        !permissionGranted -> BuiltinShellFailure.ShizukuPermissionNeeded
        else -> BuiltinShellFailure.ShizukuBindFailed
    }

    companion object {
        val Unavailable = ShizukuPlatformState()
    }
}
