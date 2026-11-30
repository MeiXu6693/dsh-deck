package com.meixu6693.dshdeck.harness

import android.app.AppOpsManager
import android.content.Context
import android.os.Process
import android.provider.Settings

/**
 * HyperOS / MIUI「其他权限」的只读探测。这两个权限是厂商私有项，系统 API 只暴露一半：
 * 「显示弹出窗口」就是原生 overlay（SYSTEM_ALERT_WINDOW）；「后台弹出界面」是 MIUI 隐藏 op 10021，
 * 只能通过 AppOpsManager 的隐藏 checkOpNoThrow(int, …) 反射读取。
 */
internal object HarnessVendorPermissions {
    private const val MIUI_OP_BACKGROUND_START_ACTIVITY = 10021

    /** 「弹出窗口」：允许在其他应用上层显示。 */
    fun overlayAllowed(context: Context): Boolean = Settings.canDrawOverlays(context)

    /** 「后台弹出界面」：MODE_ALLOWED 才算允许；非 MIUI / 读不到返回 null。 */
    fun backgroundStartAllowed(context: Context): Boolean? = runCatching {
        val ops = context.getSystemService(AppOpsManager::class.java)
        val method = ops.javaClass.getMethod(
            "checkOpNoThrow",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            String::class.java,
        )
        val mode = method.invoke(ops, MIUI_OP_BACKGROUND_START_ACTIVITY, Process.myUid(), context.packageName) as Int
        mode == AppOpsManager.MODE_ALLOWED
    }.getOrNull()
}
