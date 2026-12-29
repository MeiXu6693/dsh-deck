package com.meixu6693.dshdeck.harness

import android.content.Context
import com.meixu6693.dshdeck.core.cap.phone.grant.PhoneGrantStore
import com.meixu6693.dshdeck.cap.phone.PhoneServices
import com.meixu6693.dshdeck.core.device.shell.HelperSource
import com.meixu6693.dshdeck.core.harness.PhoneCapabilities
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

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
    @get:Synchronized val operationScreen get() = if (prefs.getBoolean("mainScreen", false)) "main" else "secondary"

    @Synchronized fun setOperationScreen(value: String): Boolean {
        if (value != "main" && value != "secondary") return false
        val previous = operationScreen
        if (previous == value) return true
        webVersion++
        val saved = prefs.edit().putBoolean("mainScreen", value == "main").commit()
        if (!saved) prefs.edit().putBoolean("mainScreen", previous == "main").apply()
        return saved
    }

    private var lastTools: Set<String>? = null

    fun webTools() = PhoneServices.of(app).interactiveTools(operationScreen == "main")

    @Synchronized fun webGeneration(): Long {
        // A claim for full control cannot survive a downgrade to read-only,
        // and a read-only claim must not silently gain input on reconnect.
        val tools = webTools()
        if (lastTools != tools) {
            if (lastTools != null) webVersion++
            lastTools = tools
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

    fun terminalStatus(): kotlinx.serialization.json.JsonObject {
        val phone = PhoneServices.of(app)
        val manager = phone.shellManager
        val source = phone.hub.shell.value?.takeIf { it.asBinder().isBinderAlive }
            ?.let(phone.hub::sourceOf)?.takeIf(manager::sourceEnabled)
        val mode = terminal.value
        val diagnostic = PhoneCapabilities.terminalStatus(
            mode, source, manager.shizuku.state.value,
            manager.sourceEnabled(HelperSource.Shizuku), manager.sourceEnabled(HelperSource.WirelessDebugging),
            manager.wirelessPaired, manager.root.state.value.enabled,
        )
        // Keep transport diagnostics on the phone. Only the shell itself
        // can establish the execution UID once a terminal is actually opened.
        val state = when {
            mode == "off" -> "off"
            mode == "root" && manager.root.state.value.enabled -> "available"
            mode == "helper" && source != null -> "available"
            mode == "helper" && diagnostic["helperRecovery"] == JsonPrimitive(true) -> "recoverable"
            else -> "unavailable"
        }
        return buildJsonObject { put("state", state) }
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
