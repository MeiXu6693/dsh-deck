package com.meixu6693.dshdeck.settings

import android.content.Context
import com.meixu6693.dshdeck.core.cap.phone.ClickPolicy

/** 每应用点击策略覆盖（自动 / 需确认 / 禁止）。未设置的包按 ClickPolicy 内置规则。 */
object ClickPolicyStore {
    private const val PREFS = "deck-click-policy"
    @Volatile private var prefs: android.content.SharedPreferences? = null

    fun init(context: Context) {
        if (prefs == null) prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    fun strategyOf(packageName: String): ClickPolicy.Strategy? =
        prefs?.getString(packageName, null)?.let { runCatching { ClickPolicy.Strategy.valueOf(it) }.getOrNull() }

    fun setStrategy(packageName: String, strategy: ClickPolicy.Strategy) {
        prefs?.edit()?.putString(packageName, strategy.name)?.apply()
    }

    fun clearStrategy(packageName: String) { prefs?.edit()?.remove(packageName)?.apply() }

    fun all(): Map<String, String> = prefs?.all.orEmpty().mapValues { it.value as? String ?: "" }
}