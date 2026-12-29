package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.cap.sandbox.sessionPreferences
import android.content.Context

internal class HarnessSettings(context: Context) {
    private val prefs = context.sessionPreferences("harness-sessions")

    var updateChannel: HarnessChannel
        get() = HarnessChannel.entries.firstOrNull { it.name == prefs.getString("update-channel", null) }
            ?: HarnessChannel.Latest
        set(value) { prefs.edit().putString("update-channel", value.name).apply() }

    var dailyUpdates: Boolean
        get() = prefs.getBoolean("daily-updates", true)
        set(value) { prefs.edit().putBoolean("daily-updates", value).apply() }

    var lastUpdateDay: String?
        get() = prefs.getString("last-update-day", null)
        set(value) { prefs.edit().putString("last-update-day", value).apply() }

    /**
     * 启动时交给 DSH 的默认沙箱模式(DSH_PERMISSION_MODE)。null 表示不覆盖,
     * 用 DSH 自己的 sandbox-policy 默认值;值就是模式 id,这里不枚举模式。
     */
    var permissionMode: String?
        get() = prefs.getString("file-permission", null)?.let(::migratePermissionMode)
        set(value) {
            val editor = prefs.edit()
            if (value == null) editor.remove("file-permission") else editor.putString("file-permission", value)
            editor.apply()
        }

    private fun migratePermissionMode(raw: String): String? = when (raw) {
        "Workspace" -> "workspace-write"
        "ReadOnly" -> "read-only"
        else -> raw.takeIf { it.matches(PERMISSION_MODE) }
    }

    var keepResident: Boolean
        get() = prefs.getBoolean("keep-resident", false)
        set(value) { prefs.edit().putBoolean("keep-resident", value).apply() }

    fun selected(conversation: String?): Boolean =
        conversation != null && prefs.getBoolean("engine:$conversation", false)

    fun select(conversation: String) {
        check(prefs.edit().putBoolean("engine:$conversation", true).commit())
    }

    private companion object {
        val PERMISSION_MODE = Regex("[a-z0-9][a-z0-9-]{0,63}")
    }
}
