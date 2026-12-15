package com.meixu6693.dshdeck.settings

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.meixu6693.dshdeck.core.cap.phone.grant.GrantDecision
import com.meixu6693.dshdeck.core.cap.phone.grant.PhoneCapabilityGroup
import com.meixu6693.dshdeck.core.cap.phone.grant.PhoneTarget
import com.meixu6693.dshdeck.harness.PhoneControlSettings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Web 设置页的手机控制授权面：读快照、改单个授权、撤销应用、开关能力组。
 * 只碰 PhoneGrantStore 的公开方法，不参与调用链决策。
 */
internal object PhoneGrantBridge {
    /** 应用列表的一行：allowed/denied 保留给旧 bridge，changed 是四个能力组里的非默认项数。 */
    private data class AppRow(
        val packageName: String,
        val label: String,
        val allowed: Int,
        val denied: Int,
        val changed: Int,
        val changedAt: Long,
    )

    private val groupTitles = linkedMapOf(
        PhoneCapabilityGroup.OBSERVE to "观察屏幕",
        PhoneCapabilityGroup.INPUT to "操作界面",
        PhoneCapabilityGroup.LAUNCH_APP to "启动应用",
        PhoneCapabilityGroup.SYSTEM_COMMAND to "系统命令",
    )

    fun snapshot(context: Context, settings: PhoneControlSettings): String {
        val store = settings.grants
        val decisions = linkedMapOf<PhoneTarget, MutableMap<String, String>>()
        val root = runCatching { Json.parseToJsonElement(store.snapshot()) as? JsonObject }.getOrNull()
        fun collect(key: String, value: String) {
            (root?.get(key) as? JsonArray)?.forEach { element ->
                val obj = element as? JsonObject ?: return@forEach
                val pkg = (obj["package"] as? JsonPrimitive)?.contentOrNull ?: return@forEach
                val user = (obj["user"] as? JsonPrimitive)?.intOrNull ?: 0
                val group = (obj["group"] as? JsonPrimitive)?.contentOrNull ?: return@forEach
                decisions.getOrPut(PhoneTarget(pkg, user)) { mutableMapOf() }[group] = value
            }
        }
        collect("allowed", "allow")
        collect("denied", "deny")
        collect("forcedAsk", "ask")
        return buildJsonObject {
            put("enabled", settings.enabled.value)
            putJsonArray("groups") {
                groupTitles.forEach { (group, title) ->
                    add(buildJsonObject {
                        put("key", group.name)
                        put("title", title)
                        put("on", store.groupMode(group) != GrantDecision.Deny)
                        put("mode", modeKey(store.groupMode(group)))
                    })
                }
            }
            putJsonArray("apps") {
                decisions.forEach { (target, groups) ->
                    add(buildJsonObject {
                        put("package", target.packageName)
                        put("user", target.user)
                        put("label", labelOf(context, target.packageName))
                        putJsonArray("grants") {
                            groupTitles.forEach { (group, title) ->
                                add(buildJsonObject {
                                    put("key", group.name)
                                    put("title", title)
                                    put("decision", groups[group.name] ?: "default")
                                })
                            }
                        }
                    })
                }
            }
        }.toString()
    }

    fun setGrant(settings: PhoneControlSettings, packageName: String, user: Int, groupKey: String, decision: String): Boolean {
        val group = PhoneCapabilityGroup.entries.firstOrNull { it.name == groupKey } ?: return false
        val target = PhoneTarget(packageName, user)
        val store = settings.grants
        when (decision) {
            "allow" -> store.allowAlways(group, target)
            "deny" -> store.deny(group, target)
            "ask" -> store.forceAsk(group, target)
            "default" -> store.clear(group, target)
            else -> return false
        }
        if (decision == "default") settings.forgetGrantChange(target, group) else settings.noteGrantChange(target, group)
        settings.saveGrants()
        return true
    }

    fun revoke(settings: PhoneControlSettings, packageName: String, user: Int): Boolean {
        val target = PhoneTarget(packageName, user)
        settings.grants.revoke(target)
        settings.forgetGrantChanges(target)
        settings.saveGrants()
        return true
    }

    /**
     * 「应用授权」列表：全部已安装应用，改过授权的（任意非默认项，含每次询问）置顶按时间倒序。
     * changed 是四个能力组里非默认决策的数量；没有「已安装应用信息」权限时返回 needsPermission，
     * 由页面引导去系统授权。
     */
    fun apps(context: Context, settings: PhoneControlSettings, query: String, offset: Int, limit: Int): String {
        val permission = "com.android.permission.GET_INSTALLED_APPS"
        if (context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            return buildJsonObject {
                put("needsPermission", true)
                put("total", 0)
                putJsonArray("apps") {}
            }.toString()
        }
        val decisions = decisions(settings)
        val pm = context.packageManager
        val infos = runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledApplications(0)
            }
        }.getOrDefault(emptyList())
        val needle = query.trim().lowercase()
        val items = infos.map { info ->
            val pkg = info.packageName
            val label = runCatching { pm.getApplicationLabel(info).toString() }.getOrDefault(pkg)
            val target = PhoneTarget(pkg, 0)
            val map = decisions[target].orEmpty()
            AppRow(
                packageName = pkg,
                label = label,
                allowed = map.count { it.value == "allow" },
                denied = map.count { it.value == "deny" },
                changed = map.size,
                changedAt = if (map.isEmpty()) 0L else settings.lastGrantChange(target),
            )
        }.filter { item ->
            val visible = item.changed > 0 || (pm.getLaunchIntentForPackage(item.packageName) != null)
            visible && item.packageName != context.packageName &&
                (needle.isEmpty() || item.label.lowercase().contains(needle) || item.packageName.contains(needle))
        }.sortedWith(
            compareByDescending<AppRow> { it.changedAt > 0 }
                .thenByDescending { it.changedAt }
                .thenBy { it.label.lowercase() },
        )
        val page = items.drop(offset.coerceAtLeast(0)).take(limit.coerceIn(1, 200))
        return buildJsonObject {
            put("needsPermission", false)
            put("total", items.size)
            putJsonArray("apps") {
                page.forEach { item ->
                    add(buildJsonObject {
                        put("package", item.packageName)
                        put("label", item.label)
                        put("allowed", item.allowed)
                        put("denied", item.denied)
                        put("changed", item.changed)
                        put("changedAt", item.changedAt)
                    })
                }
            }
        }.toString()
    }

    private fun decisions(settings: PhoneControlSettings): Map<PhoneTarget, Map<String, String>> {
        val root = runCatching { Json.parseToJsonElement(settings.grants.snapshot()) as? JsonObject }.getOrNull()
        val out = linkedMapOf<PhoneTarget, MutableMap<String, String>>()
        fun collect(key: String, value: String) {
            (root?.get(key) as? JsonArray)?.forEach { element ->
                val obj = element as? JsonObject ?: return@forEach
                val pkg = (obj["package"] as? JsonPrimitive)?.contentOrNull ?: return@forEach
                val user = (obj["user"] as? JsonPrimitive)?.intOrNull ?: 0
                val group = (obj["group"] as? JsonPrimitive)?.contentOrNull ?: return@forEach
                out.getOrPut(PhoneTarget(pkg, user)) { mutableMapOf() }[group] = value
            }
        }
        collect("allowed", "allow")
        collect("denied", "deny")
        collect("forcedAsk", "ask")
        return out
    }

    /** 能力组三态：allow / ask / deny。 */
    fun setGroupMode(settings: PhoneControlSettings, groupKey: String, mode: String): Boolean {
        val group = PhoneCapabilityGroup.entries.firstOrNull { it.name == groupKey } ?: return false
        val decision = when (mode) {
            "allow" -> GrantDecision.AllowAlways
            "deny" -> GrantDecision.Deny
            "ask" -> GrantDecision.Ask
            else -> return false
        }
        settings.grants.setGroupMode(group, decision)
        settings.saveGrants()
        return true
    }

    private fun modeKey(decision: GrantDecision): String = when (decision) {
        GrantDecision.AllowAlways -> "allow"
        GrantDecision.Deny -> "deny"
        else -> "ask"
    }

    fun setGroupEnabled(settings: PhoneControlSettings, groupKey: String, enabled: Boolean): Boolean {
        val group = PhoneCapabilityGroup.entries.firstOrNull { it.name == groupKey } ?: return false
        settings.grants.setGroupEnabled(group, enabled)
        settings.saveGrants()
        return true
    }

    private fun labelOf(context: Context, packageName: String): String = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
    }.getOrDefault(packageName)
}
