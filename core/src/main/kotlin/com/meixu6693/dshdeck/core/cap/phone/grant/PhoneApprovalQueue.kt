package com.meixu6693.dshdeck.core.cap.phone.grant

/**
 * 等在会话里被回答的授权请求。Web 卡片点「允许」时，调用已经按 [com.meixu6693.dshdeck.core.harness.PhoneErrorCodes]
 * 返回过 phone_permission_required；批准后把授权写进 [PhoneGrantStore]，agent 重试那次调用就能过。
 */
class PhoneApprovalQueue(
    private val ttlMs: Long = 5 * 60_000L,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    data class Pending(
        val key: Int,
        val group: PhoneCapabilityGroup,
        val target: PhoneTarget,
        val session: String,
        /** 记住 = 这个能力组对这个应用长期放行；否则只放行这一次。 */
        val rememberable: Boolean,
        val at: Long,
    )

    private val pending = LinkedHashMap<Int, Pending>()
    private var next = 1

    @Synchronized
    fun request(group: PhoneCapabilityGroup, target: PhoneTarget, session: String, rememberable: Boolean): Pending {
        purge()
        // 同一个会话对同一个应用、同一个能力组的重复请求复用同一个 key：
        // agent 常会重试一次调用，若每次换新 key，会话里的卡片点「允许」就会 already gone。
        pending.values.firstOrNull {
            it.group == group && it.target == target && it.session == session
        }?.let { return it.copy(at = clock()) }
        val key = next++
        val entry = Pending(key, group, target, session, rememberable, clock())
        pending[key] = entry
        return entry
    }

    /** 用户点了「允许」：写授权并取走请求；键不存在返回 null。 */
    @Synchronized
    fun approve(key: Int, grants: PhoneGrantStore, remember: Boolean): Pending? {
        purge()
        val entry = pending.remove(key) ?: return null
        if (remember && entry.rememberable) grants.allowAlways(entry.group, entry.target)
        else grants.allowOnce(entry.group, entry.target, entry.session)
        return entry
    }

    /** 用户点了「拒绝」：这一轮不再重复问同一个应用。 */
    @Synchronized
    fun decline(key: Int, grants: PhoneGrantStore): Pending? {
        purge()
        val entry = pending.remove(key) ?: return null
        grants.deny(entry.group, entry.target)
        return entry
    }

    @Synchronized
    fun size(): Int = pending.size

    private fun purge() {
        val cutoff = clock() - ttlMs
        pending.values.removeAll { it.at < cutoff }
    }
}