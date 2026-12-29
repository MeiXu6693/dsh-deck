package com.meixu6693.dshdeck.harness

import android.content.Context
import com.meixu6693.dshdeck.core.cap.phone.grant.PhoneGrantStore
import com.meixu6693.dshdeck.cap.phone.PhoneServices
import com.meixu6693.dshdeck.core.device.shell.HelperSource
import com.meixu6693.dshdeck.core.harness.PhoneCapabilities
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

    @Synchronized fun webGeneration(): Long = webVersion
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
        return PhoneCapabilities.terminalStatus(
            terminal.value, source, manager.shizuku.state.value,
            manager.sourceEnabled(HelperSource.Shizuku), manager.sourceEnabled(HelperSource.WirelessDebugging),
            manager.wirelessPaired, manager.root.state.value.enabled,
        )
    }

    @Synchronized fun setTerminal(mode: String): Boolean {
        if (mode !in listOf("off", "helper", "root")) return false
        _terminal.value = mode
        return prefs.edit().putString("terminalMode", mode).commit()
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
