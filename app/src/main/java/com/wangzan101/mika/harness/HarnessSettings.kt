package com.wangzan101.mika.harness

import android.content.Context
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.activeApiKey
import com.wangzan101.mika.settings.hasKey
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal enum class HarnessProvider(val route: String, val model: String, val envKey: String) {
    Auto("", "", ""),
    OpenCodeGo("opencode-go", "deepseek-v4-pro", "OPENCODE_API_KEY"),
    DeepSeek("deepseek-official", "deepseek-v4-flash", "DEEPSEEK_API_KEY");

    fun providerId(store: ProviderStore): String? = store.providers.value.firstOrNull { provider ->
        val url = provider.baseUrl.toHttpUrlOrNull() ?: return@firstOrNull false
        url.isHttps && url.port == 443 && store.hasKey(provider.id) && when (this) {
            Auto -> false
            OpenCodeGo -> url.host == "opencode.ai" &&
                (url.encodedPath.startsWith("/zen/go/") || url.encodedPath.startsWith("/inference/go/"))
            DeepSeek -> url.host == "api.deepseek.com"
        }
    }?.id

    fun configured(store: ProviderStore): HarnessProvider? =
        if (this == Auto) listOf(OpenCodeGo, DeepSeek).firstOrNull { it.providerId(store) != null }
        else takeIf { it.providerId(store) != null }

    fun credentials(store: ProviderStore): Map<String, String>? =
        providerId(store)?.let(store::activeApiKey)?.let { mapOf(envKey to it) }
}

internal enum class HarnessFilePermission(val mode: String) {
    Workspace("workspace-write"), ReadOnly("read-only")
}

internal class HarnessSettings(context: Context) {
    private val prefs = context.getSharedPreferences("harness-sessions", Context.MODE_PRIVATE)

    var provider: HarnessProvider
        get() = HarnessProvider.entries.firstOrNull { it.name == prefs.getString("provider", null) } ?: HarnessProvider.Auto
        set(value) { prefs.edit().putString("provider", value.name).apply() }

    var filePermission: HarnessFilePermission
        get() = HarnessFilePermission.entries.firstOrNull { it.name == prefs.getString("file-permission", null) }
            ?: HarnessFilePermission.Workspace
        set(value) { prefs.edit().putString("file-permission", value.name).apply() }

    fun selected(conversation: String?): Boolean =
        conversation != null && prefs.getBoolean("engine:$conversation", false)

    fun select(conversation: String) {
        check(prefs.edit().putBoolean("engine:$conversation", true).commit())
    }

    data class Session(val id: String, val permission: HarnessFilePermission)

    fun session(conversation: String, workspace: String): Session? {
        val id = prefs.getString("session:$conversation", null) ?: return null
        val storedWorkspace = prefs.getString("session-workspace:$conversation", null) ?: "c:harness-$conversation"
        if (storedWorkspace != workspace) return null
        val mode = prefs.getString("session-permission:$conversation", null)
        return Session(id, HarnessFilePermission.entries.firstOrNull { it.name == mode } ?: HarnessFilePermission.Workspace)
    }

    fun saveSession(conversation: String, workspace: String, id: String, permission: HarnessFilePermission) {
        check(prefs.edit()
            .putString("session:$conversation", id)
            .putString("session-workspace:$conversation", workspace)
            .putString("session-permission:$conversation", permission.name)
            .commit())
    }
}
