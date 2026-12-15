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
    /** 刚答复过的 key：重复点击或卡片晚到时不再报「已失效」，直接按成功处理。 */
    private val answered = LinkedHashMap<Int, Long>()
    private var next = 1

    @Synchronized
    fun request(group: PhoneCapabilityGroup, target: PhoneTarget, session: String, rememberable: Boolean): Pending {
        purge()
        // 同一个会话对同一个应用、同一个能力组的重复请求复用同一个 key：
        // agent 常会重试一次调用，若每次换新 key，会话里的卡片点「允许」就会 already gone。
        // 同一个会话对同一个应用只保留一个待确认项：设置里已经允许的组不会走到这里，
        // 走到这里的都是「设置里没允许」的操作，复用同一个 key，避免 agent 重试后卡片失效。
        pending.values.firstOrNull {
            it.target == target && it.session == session
        }?.let { existing ->
            val refreshed = existing.copy(group = group, at = clock(), rememberable = existing.rememberable || rememberable)
            pending[existing.key] = refreshed
            return refreshed
        }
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
        remember(key)
        return entry
    }

    /** 用户点了「拒绝」：这一轮不再重复问同一个应用。 */
    @Synchronized
    /** 拒绝并把「拒绝」写进授权（设置里永久拒绝这个应用/能力组）。 */
    fun decline(key: Int, grants: PhoneGrantStore): Pending? {
        purge()
        val entry = pending.remove(key) ?: return null
        grants.deny(entry.group, entry.target)
        remember(key)
        return entry
    }

    /** 只拒绝这一次调用，不写任何持久授权；下次操作会重新询问。 */
    fun declineOnce(key: Int): Pending? {
        purge()
        return pending.remove(key)?.also { remember(key) }
    }

    /** 这个 key 刚刚被答复过（允许或拒绝）：重复点击不再当成失败。 */
    @Synchronized
    fun wasAnswered(key: Int): Boolean = answered.containsKey(key)

    private fun remember(key: Int) {
        answered[key] = clock()
        while (answered.size > 32) answered.remove(answered.keys.first())
    }

    @Synchronized
    fun size(): Int = pending.size

    private fun purge() {
        val cutoff = clock() - ttlMs
        pending.values.removeAll { it.at < cutoff }
    }
}