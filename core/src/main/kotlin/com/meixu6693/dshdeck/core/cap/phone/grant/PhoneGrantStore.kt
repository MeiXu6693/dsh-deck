package com.meixu6693.dshdeck.core.cap.phone.grant

/** 设置页里的四个权限开关；与工具一一对应。 */
enum class PhoneCapabilityGroup { OBSERVE, INPUT, LAUNCH_APP, SYSTEM_COMMAND }

/** 授权对象：目标应用 + Android 用户。 */
data class PhoneTarget(val packageName: String, val user: Int = 0)

/** 调用来源；定时任务不继承普通会话的授权。 */
enum class PhoneSource { Web, Sdk, Schedule }

enum class GrantDecision { AllowAlways, AllowOnce, Deny, Ask }

/**
 * 授权模型（纯内存，持久化由调用方负责）。
 *
 * 规则见设计 §4：
 * - 普通操作按「能力组 × 目标应用」全局记忆，允许过就不再问；
 * - 「仅这次」只作用于发起它的会话，不写全局；
 * - 系统命令永远逐条确认，不落全局；
 * - 定时任务单独问，只有用户在卡片上勾了「记住此任务」才放行。
 */
class PhoneGrantStore {
    private val globalAllowed = HashSet<Pair<PhoneCapabilityGroup, PhoneTarget>>()
    private val globalDenied = HashSet<Pair<PhoneCapabilityGroup, PhoneTarget>>()
    private val onceBySession = HashMap<String, MutableSet<Pair<PhoneCapabilityGroup, PhoneTarget>>>()
    private val rememberedTasks = HashSet<String>()

    @Synchronized
    fun decide(
        group: PhoneCapabilityGroup,
        target: PhoneTarget,
        sessionId: String,
        source: PhoneSource,
        taskId: String? = null,
    ): GrantDecision {
        val key = group to target
        if (group == PhoneCapabilityGroup.SYSTEM_COMMAND) return GrantDecision.Ask
        if (key in globalDenied) return GrantDecision.Deny
        if (source == PhoneSource.Schedule) {
            if (taskId == null) return GrantDecision.Ask
            return if (taskKey(taskId, key) in rememberedTasks) GrantDecision.AllowAlways else GrantDecision.Ask
        }
        if (key in globalAllowed) return GrantDecision.AllowAlways
        if (key in onceBySession[sessionId].orEmpty()) return GrantDecision.AllowOnce
        return GrantDecision.Ask
    }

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
        rememberedTasks.add(taskKey(taskId, group to target))
    }

    @Synchronized
    fun revokeAll() {
        globalAllowed.clear()
        globalDenied.clear()
        onceBySession.clear()
        rememberedTasks.clear()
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

    private fun taskKey(taskId: String, key: Pair<PhoneCapabilityGroup, PhoneTarget>) = "$taskId|$key"
}