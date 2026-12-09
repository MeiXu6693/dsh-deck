package com.meixu6693.dshdeck.core.cap.phone.grant

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** 设置页里的四个权限开关；与工具一一对应。 */
enum class PhoneCapabilityGroup { OBSERVE, INPUT, LAUNCH_APP, SYSTEM_COMMAND }

/** 授权对象：目标应用 + Android 用户。 */
data class PhoneTarget(val packageName: String, val user: Int = 0)

/** 调用来源；定时任务不继承普通会话的授权。 */
enum class PhoneSource { Web, Sdk, Schedule }

enum class GrantDecision { AllowAlways, AllowOnce, Deny, Ask }

/**
 * 授权模型（内存 + 可序列化快照）。
 *
 * 规则见设计 §4：
 * - 普通操作按「能力组 × 目标应用」全局记忆，允许过就不再问；
 * - 「仅这次」只作用于发起它的会话，不写全局、不持久化；
 * - 系统命令永远逐条确认，不落全局；
 * - 定时任务单独问，只有用户在卡片上勾了「记住此任务」才放行。
 */
class PhoneGrantStore {
    private data class RememberedTask(
        val taskId: String,
        val group: PhoneCapabilityGroup,
        val target: PhoneTarget,
    )

    private val globalAllowed = HashSet<Pair<PhoneCapabilityGroup, PhoneTarget>>()
    private val globalDenied = HashSet<Pair<PhoneCapabilityGroup, PhoneTarget>>()
    private val onceBySession = HashMap<String, MutableSet<Pair<PhoneCapabilityGroup, PhoneTarget>>>()
    private val rememberedTasks = HashSet<RememberedTask>()
    /** 设置页上的四个总开关；关掉后该能力组一律拒绝。 */
    private val disabledGroups = HashSet<PhoneCapabilityGroup>()

    @Synchronized
    fun decide(
        group: PhoneCapabilityGroup,
        target: PhoneTarget,
        sessionId: String,
        source: PhoneSource,
        taskId: String? = null,
    ): GrantDecision {
        if (group in disabledGroups) return GrantDecision.Deny
        val key = group to target
        if (group == PhoneCapabilityGroup.SYSTEM_COMMAND) return GrantDecision.Ask
        if (key in globalDenied) return GrantDecision.Deny
        if (source == PhoneSource.Schedule) {
            if (taskId == null) return GrantDecision.Ask
            val remembered = RememberedTask(taskId, group, target) in rememberedTasks
            return if (remembered) GrantDecision.AllowAlways else GrantDecision.Ask
        }
        if (key in globalAllowed) return GrantDecision.AllowAlways
        if (key in onceBySession[sessionId].orEmpty()) return GrantDecision.AllowOnce
        return GrantDecision.Ask
    }

    /** 设置页总开关。 */
    @Synchronized
    fun setGroupEnabled(group: PhoneCapabilityGroup, enabled: Boolean) {
        if (enabled) disabledGroups.remove(group) else disabledGroups.add(group)
    }

    @Synchronized
    fun isGroupEnabled(group: PhoneCapabilityGroup): Boolean = group !in disabledGroups

    /** 用户点了「这个应用以后都允许」。 */
    @Synchronized
    fun allowAlways(group: PhoneCapabilityGroup, target: PhoneTarget) {
        if (group == PhoneCapabilityGroup.SYSTEM_COMMAND) return
        globalDenied.remove(group to target)
        globalAllowed.add(group to target)
    }

    /** 用户点了「仅这次」。 */
    @Synchronized
    fun allowOnce(group: PhoneCapabilityGroup, target: PhoneTarget, sessionId: String) {
        onceBySession.getOrPut(sessionId) { HashSet() }.add(group to target)
    }

    /** 用户点了「拒绝」；在设置页清除前一直拒绝。 */
    @Synchronized
    fun deny(group: PhoneCapabilityGroup, target: PhoneTarget) {
        globalAllowed.remove(group to target)
        globalDenied.add(group to target)
    }

    /** 定时任务卡片上的「记住此任务」。 */
    @Synchronized
    fun rememberTask(taskId: String, group: PhoneCapabilityGroup, target: PhoneTarget) {
        rememberedTasks.add(RememberedTask(taskId, group, target))
    }

    @Synchronized
    fun revokeAll() {
        globalAllowed.clear()
        globalDenied.clear()
        onceBySession.clear()
        rememberedTasks.clear()
    }

    /** 设置页把某一组恢复成「每次询问」：只清这一对授权。 */
    @Synchronized
    fun clear(group: PhoneCapabilityGroup, target: PhoneTarget) {
        globalAllowed.remove(group to target)
        globalDenied.remove(group to target)
        onceBySession.values.forEach { it.remove(group to target) }
    }

    /** 撤权只影响该应用，其它应用不受影响。 */
    @Synchronized
    fun revoke(target: PhoneTarget) {
        globalAllowed.removeAll { it.second == target }
        globalDenied.removeAll { it.second == target }
        onceBySession.values.forEach { it.removeAll { pair -> pair.second == target } }
    }

    @Synchronized
    fun revoke(group: PhoneCapabilityGroup) {
        globalAllowed.removeAll { it.first == group }
        globalDenied.removeAll { it.first == group }
        onceBySession.values.forEach { it.removeAll { pair -> pair.first == group } }
    }

    @Synchronized
    fun rememberedTaskCount(): Int = rememberedTasks.size

    /** 设置页展示：已授权的应用与能力组。 */
    @Synchronized
    fun grantedApps(): Map<PhoneTarget, Set<PhoneCapabilityGroup>> =
        globalAllowed.groupBy({ it.second }, { it.first }).mapValues { it.value.toSet() }

    /** 持久化快照；「仅这次」的授权不写入。 */
    @Synchronized
    fun snapshot(): String = buildJsonObject {
        putJsonArray("allowed") {
            globalAllowed.forEach { (group, target) -> add(entry(group, target)) }
        }
        putJsonArray("denied") {
            globalDenied.forEach { (group, target) -> add(entry(group, target)) }
        }
        putJsonArray("disabledGroups") {
            disabledGroups.forEach { add(JsonPrimitive(it.name)) }
        }
        putJsonArray("tasks") {
            rememberedTasks.forEach { task ->
                add(entry(task.group, task.target).let { taskEntry(it, task.taskId) })
            }
        }
    }.toString()

    /** 读取快照；损坏或含未知枚举值时跳过对应条目，不抛异常。 */
    @Synchronized
    fun restore(raw: String?) {
        revokeAll()
        if (raw.isNullOrBlank()) return
        val root = runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return
        (root["allowed"] as? JsonArray)?.forEach { element ->
            (element as? JsonObject)?.let { obj ->
                val parsed = parseEntry(obj)
                if (parsed != null) globalAllowed.add(parsed)
            }
        }
        (root["denied"] as? JsonArray)?.forEach { element ->
            (element as? JsonObject)?.let { obj ->
                val parsed = parseEntry(obj)
                if (parsed != null) globalDenied.add(parsed)
            }
        }
        (root["disabledGroups"] as? JsonArray)?.forEach { element ->
            val name = (element as? JsonPrimitive)?.contentOrNull ?: return@forEach
            PhoneCapabilityGroup.entries.firstOrNull { it.name == name }?.let { disabledGroups.add(it) }
        }
        (root["tasks"] as? JsonArray)?.forEach { element ->
            val obj = element as? JsonObject ?: return@forEach
            val parsed = parseEntry(obj) ?: return@forEach
            val taskId = (obj["task"] as? JsonPrimitive)?.contentOrNull ?: return@forEach
            rememberedTasks.add(RememberedTask(taskId, parsed.first, parsed.second))
        }
    }

    private fun entry(group: PhoneCapabilityGroup, target: PhoneTarget) = buildJsonObject {
        put("group", group.name)
        put("package", target.packageName)
        put("user", target.user)
    }

    private fun taskEntry(base: JsonObject, taskId: String) = buildJsonObject {
        base.forEach { (key, value) -> put(key, value) }
        put("task", taskId)
    }

    private fun parseEntry(obj: JsonObject): Pair<PhoneCapabilityGroup, PhoneTarget>? {
        val group = (obj["group"] as? JsonPrimitive)?.contentOrNull
            ?.let { name -> PhoneCapabilityGroup.entries.firstOrNull { it.name == name } } ?: return null
        val pkg = (obj["package"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        val user = (obj["user"] as? JsonPrimitive)?.intOrNull ?: 0
        return group to PhoneTarget(pkg, user)
    }
}