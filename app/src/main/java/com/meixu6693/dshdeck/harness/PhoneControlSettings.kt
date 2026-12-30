package com.meixu6693.dshdeck.harness

import android.content.Context
import com.meixu6693.dshdeck.core.cap.phone.grant.PhoneGrantStore
import com.meixu6693.dshdeck.cap.phone.PhoneServices
import com.meixu6693.dshdeck.core.cap.phone.grant.PhoneToolCatalog
import com.meixu6693.dshdeck.core.harness.PhoneCapabilities
import com.meixu6693.dshdeck.core.model.ToolSpec
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** DSH owns Web activation. The persisted enabled flag applies only to SDK and scheduled tasks. */
internal class PhoneControlSettings private constructor(context: Context) {
    private val app = context.applicationContext
    private val prefs = context.getSharedPreferences("deck-phone-control", Context.MODE_PRIVATE)

    /** 仅供 SDK 和定时任务使用。Web 的应用授权由 DSH 持有。 */
    val grants = PhoneGrantStore().also { it.restore(prefs.getString("grants", null)) }

    @Synchronized fun saveGrants() {
        prefs.edit().putString("grants", grants.snapshot()).commit()
    }

    private val _enabled = MutableStateFlow(prefs.getBoolean("enabled", true))
    val enabled = _enabled.asStateFlow()
    @Volatile private var version = 0L
    private var webVersion = 0L
    // Limit the fallback provider without disabling accessibility for an advanced
    // connection or changing the user's Android assistant role.
    private val basicChoice = MutableStateFlow(
        if (prefs.contains("basicEnabled")) prefs.getBoolean("basicEnabled", false) else null,
    )
    val basicChanges = basicChoice.asStateFlow()
    // A lost service must not look like an explicit opt-out from basic control.
    val basicEnabled get() = basicChoice.value ?: PhoneServices.of(app).let {
        it.basicAuthorized() || it.recoverySettings.accessibilitySeen
    }

    fun needsAccessibility() = PhoneServices.of(app).needsAccessibility()

    @Synchronized fun setBasicEnabled(on: Boolean): Boolean {
        val previous = basicEnabled
        if (!prefs.edit().putBoolean("basicEnabled", on).commit()) {
            prefs.edit().putBoolean("basicEnabled", previous).apply()
            return false
        }
        basicChoice.value = on
        webVersion++
        return true
    }

    // A basic-only grant has no secondary display. Preserve the preferred screen so
    // a short service interruption cannot permanently change an advanced connection.
    val operationScreen get() = if (prefs.getBoolean("mainScreen", false) ||
        PhoneServices.of(app).basicOnly()) "main" else "secondary"

    @Synchronized fun setOperationScreen(value: String): Boolean {
        if (value != "main" && value != "secondary") return false
        if (value == "secondary" && PhoneServices.of(app).basicOnly()) return false
        val previous = if (prefs.getBoolean("mainScreen", false)) "main" else "secondary"
        if (previous == value) return true
        webVersion++
        val saved = prefs.edit().putBoolean("mainScreen", value == "main").commit()
        if (!saved) prefs.edit().putBoolean("mainScreen", previous == "main").apply()
        return saved
    }

    private var lastTools: Set<String>? = null
    private var lastScreen: String? = null

    fun webTools() = PhoneServices.of(app).interactiveTools(operationScreen == "main")

    @Synchronized fun webGeneration(): Long {
        // A claim for full control cannot survive a downgrade to read-only,
        // and a read-only claim must not silently gain input on reconnect.
        val screen = operationScreen
        val tools = PhoneServices.of(app).interactiveTools(screen == "main")
        if (lastTools != tools || lastScreen != screen) {
            if (lastTools != null) webVersion++
            lastTools = tools
            lastScreen = screen
        }
        return webVersion
    }
    val sessions = ConcurrentHashMap<String, Session>()

    class Session {
        val targets = mutableSetOf<String>()
        var commands = false
        var denied = false
    }

    private val _terminal = MutableStateFlow(prefs.getString("terminalMode", null) ?: "off")
    val terminal = _terminal.asStateFlow()

    fun terminalStatus() = PhoneServices.of(app).let { phone ->
        PhoneCapabilities.terminalStatus(
            terminal.value, phone.helperConnected(), phone.helperRecoverable(), phone.shellManager.root.state.value.enabled,
        )
    }

    /** SDK tasks retain their own grants. Only a real call may try to reconnect. */
    fun sdkTools(offered: List<ToolSpec>): List<ToolSpec> {
        if (generation() == null) return emptyList()
        val display = PhoneServices.of(app).sdkDisplayAvailable()
        return offered.filter { tool ->
            val group = PhoneToolCatalog.groupOf(tool.name)
            when {
                group != null && !grants.isGroupEnabled(group) -> false
                tool.name == "phone_list_apps" -> true
                tool.name == "hand_to_user" -> display
                tool.name == "request_confirmation" -> true
                else -> PhoneToolCatalog.isPublic(tool.name) && display
            }
        }
    }

    @Synchronized fun setTerminal(mode: String): Boolean {
        if (mode !in listOf("off", "helper", "root")) return false
        if (mode == _terminal.value) return true
        if (!prefs.edit().putString("terminalMode", mode).commit()) {
            prefs.edit().putString("terminalMode", _terminal.value).apply()
            return false
        }
        _terminal.value = mode
        return true
    }

    @Synchronized fun generation(): Long? = version.takeIf { _enabled.value }

    @Synchronized fun setEnabled(enabled: Boolean) {
        if (_enabled.value == enabled) return
        if (!enabled) {
            _enabled.value = false
            version++
            sessions.clear()
        }
        if (prefs.edit().putBoolean("enabled", enabled).commit() && enabled) _enabled.value = true
    }

    @Synchronized fun revoke() {
        webVersion++
        version++
        sessions.clear()
        setTerminal("off")
        grants.revokeAll()
        saveGrants()
        prefs.edit().apply {
            prefs.all.keys.filter { it.startsWith("schedule:") }.forEach(::remove)
        }.commit()
    }

    @Synchronized fun remembered(key: String, epoch: Long): Boolean = generation() == epoch &&
        prefs.getBoolean("schedule:$key", false)

    @Synchronized fun remember(key: String, epoch: Long): Boolean = generation() == epoch &&
        prefs.edit().putBoolean("schedule:$key", true).commit()

    companion object {
        @Volatile private var instance: PhoneControlSettings? = null
        fun get(context: Context): PhoneControlSettings = instance ?: synchronized(this) {
            instance ?: PhoneControlSettings(context.applicationContext).also { instance = it }
        }
    }
}
