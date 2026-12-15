package com.meixu6693.dshdeck.harness

import android.content.Context
import com.meixu6693.dshdeck.core.cap.phone.grant.PhoneCapabilityGroup
import com.meixu6693.dshdeck.core.cap.phone.grant.PhoneGrantStore
import com.meixu6693.dshdeck.core.cap.phone.grant.PhoneTarget
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Native permission state shared by the Bridge and all Android phone turns. */
internal class PhoneControlSettings private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("deck-phone-control", Context.MODE_PRIVATE)

    /** 按「能力组 × 应用 × Android 用户」的全局授权，见设计 §4。 */
    val grants = PhoneGrantStore().also { it.restore(prefs.getString("grants", null)) }

    /** 授权改动时间（应用#用户#能力组 → 毫秒），设置页用来把改过的应用置顶。 */
    private val grantChanges = mutableMapOf<String, Long>().apply {
        prefs.getString("grantChanges", null)?.split(';')?.forEach { entry ->
            val parts = entry.split('=')
            if (parts.size == 2) parts[1].toLongOrNull()?.let { value -> this[parts[0]] = value }
        }
    }

    @Synchronized
    fun noteGrantChange(target: PhoneTarget, group: PhoneCapabilityGroup) {
        grantChanges[changeKey(target, group)] = System.currentTimeMillis()
        persistGrantChanges()
    }

    @Synchronized
    fun forgetGrantChanges(target: PhoneTarget) {
        val prefix = "${'$'}{target.packageName}#${'$'}{target.user}#"
        if (grantChanges.keys.removeAll { it.startsWith(prefix) }) persistGrantChanges()
    }

    @Synchronized
    fun forgetGrantChange(target: PhoneTarget, group: PhoneCapabilityGroup) {
        if (grantChanges.remove(changeKey(target, group)) != null) persistGrantChanges()
    }

    @Synchronized
    fun lastGrantChange(target: PhoneTarget): Long {
        val prefix = "${'$'}{target.packageName}#${'$'}{target.user}#"
        return grantChanges.filterKeys { it.startsWith(prefix) }.values.maxOrNull() ?: 0L
    }

    private fun changeKey(target: PhoneTarget, group: PhoneCapabilityGroup) =
        "${'$'}{target.packageName}#${'$'}{target.user}#${'$'}{group.name}"

    private fun persistGrantChanges() {
        prefs.edit().putString("grantChanges", grantChanges.entries.joinToString(";") { "${'$'}{it.key}=${'$'}{it.value}" }).apply()
    }

    /** 会话里等着被回答的授权请求（Web 卡片上的「允许 / 拒绝」）。 */
    val approvals = com.meixu6693.dshdeck.core.cap.phone.grant.PhoneApprovalQueue()

    @Synchronized fun saveGrants() {
        prefs.edit().putString("grants", grants.snapshot()).commit()
    }

    private val _enabled = MutableStateFlow(prefs.getBoolean("enabled", true))
    val enabled = _enabled.asStateFlow()
    @Volatile private var version = 0L
    val sessions = ConcurrentHashMap<String, Session>()

    class Session {
        val targets = mutableSetOf<String>()
        var commands = false
        var denied = false
    }

    /** 「本次会话都允许」：按会话 id 放行所有手机操作，进程内有效。 */
    private val allowedSessions = mutableSetOf<String>()

    @Synchronized fun allowSession(session: String) { allowedSessions += session }

    @Synchronized fun sessionAllowed(session: String): Boolean = session in allowedSessions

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
        version++
        sessions.clear()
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
