package com.meixu6693.dshdeck.core.cap.phone.grant

/**
 * 执行点的统一授权判定：把工具名解析成能力组，再问 [PhoneGrantStore]。
 * 返回 null 表示该工具不受这层管理（如 ask_user / hand_to_user）。
 */
class PhonePermissionGate(private val store: PhoneGrantStore) {
    fun check(
        tool: String,
        target: PhoneTarget,
        sessionId: String,
        source: PhoneSource,
        taskId: String? = null,
    ): GrantDecision? {
        val group = PhoneToolCatalog.groupOf(tool) ?: return null
        return store.decide(group, target, sessionId, source, taskId)
    }
}