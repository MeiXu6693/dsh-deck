package com.meixu6693.dshdeck.harness

import android.content.Context
import com.meixu6693.dshdeck.settings.ProviderStore
import com.meixu6693.dshdeck.settings.activeApiKey
import com.meixu6693.dshdeck.settings.hasKey
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal enum class HarnessProvider(val route: String, val envKey: String) {
    Auto("", ""),
    OpenCodeGo("opencode-go", "OPENCODE_GO_API_KEY"),
    DeepSeek("deepseek-official", "DEEPSEEK_API_KEY");

    fun providerId(store: ProviderStore): String? = store.providers.value.firstOrNull { provider ->
        val url = provider.baseUrl.toHttpUrlOrNull() ?: return@firstOrNull false
        url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() && store.hasKey(provider.id) && when (this) {
            Auto -> false
            OpenCodeGo -> url.host == "opencode.ai" &&
                (url.encodedPath.startsWith("/zen/go/") || url.encodedPath.startsWith("/inference/go/"))
            DeepSeek -> url.host == "api.deepseek.com"
        }
    }?.id

    fun configured(store: ProviderStore): HarnessProvider? =
        if (this == Auto) HarnessProvider.entries.firstOrNull { it != Auto && it.providerId(store) != null }
        else takeIf { it.providerId(store) != null }

    fun credentials(store: ProviderStore): Map<String, String>? =
        providerId(store)?.let(store::activeApiKey)
            ?.takeIf { key -> key.isNotEmpty() && key.all { it in '!'..'~' } }
            ?.let { key ->
                buildMap {
                    put(envKey, key)
                    // ACP/SDK profile patches still name OPENCODE_API_KEY; keep the alias so
                    // switching the Web profile to the dedicated OpenCode Go key breaks nothing.
                    if (envKey != "OPENCODE_API_KEY") put("OPENCODE_API_KEY", key)
                }
            }

    /** The app-selected model for this route; null lets the DSH profile choose its own. */
    fun selectedModel(store: ProviderStore): String? {
        val providerId = providerId(store) ?: return null
        val selected = store.roles.value.main ?: return null
        return store.configs.value.firstOrNull { it.id == selected && it.providerId == providerId }
            ?.model?.takeUnless(String::isBlank)
    }
}

internal class HarnessSettings(context: Context) {
    private val prefs = context.getSharedPreferences("harness-sessions", Context.MODE_PRIVATE)

    var provider: HarnessProvider
        get() = HarnessProvider.entries.firstOrNull { it.name == prefs.getString("provider", null) } ?: HarnessProvider.Auto
        set(value) { prefs.edit().putString("provider", value.name).apply() }

    var updateChannel: HarnessChannel
        get() = HarnessChannel.entries.firstOrNull { it.name == prefs.getString("update-channel", null) }
            ?: HarnessChannel.Latest
        set(value) { prefs.edit().putString("update-channel", value.name).apply() }

    data class PendingRuntimeUpdate(val channel: HarnessChannel, val runtime: HarnessRuntimeIdentity)

    fun continueUpdateAfterAppUpgrade(channel: HarnessChannel, release: ApprovedHarnessRelease) {
        prefs.edit().putString("pending-harness-channel", channel.name)
            .putInt("pending-harness-apk-code", release.apkVersionCode)
            .putString("pending-harness-payload", release.payloadSha256)
            .putString("pending-harness-version", release.runtimeVersion).apply()
    }

    fun pendingRuntimeUpdate(currentApkCode: Int): PendingRuntimeUpdate? {
        if (currentApkCode < prefs.getInt("pending-harness-apk-code", Int.MAX_VALUE)) return null
        val channel = HarnessChannel.entries.firstOrNull { it.name == prefs.getString("pending-harness-channel", null) } ?: return null
        val version = prefs.getString("pending-harness-version", null) ?: return null
        val payload = prefs.getString("pending-harness-payload", null) ?: return null
        return PendingRuntimeUpdate(channel, HarnessRuntimeIdentity(version, payload))
    }

    fun clearPendingRuntimeUpdate() {
        prefs.edit().remove("pending-harness-channel").remove("pending-harness-apk-code")
            .remove("pending-harness-version").remove("pending-harness-payload").apply()
    }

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
