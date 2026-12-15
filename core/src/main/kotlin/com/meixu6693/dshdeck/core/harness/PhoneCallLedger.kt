package com.meixu6693.dshdeck.core.harness

import com.meixu6693.dshdeck.core.tool.ToolExecution
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 幂等表：callId → 上次结果，TTL 默认 10 分钟。
 *
 * 插件在「确认未送达」或只读工具上会自动重试，并复用同一个 callId。
 * 命中即回放上次结果，保证重试不会把同一个动作执行两遍。
 */
class PhoneCallLedger(
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Entry(val result: ToolExecution, val at: Long)

    private val entries = ConcurrentHashMap<String, Entry>()

    /** 命中则返回上次结果；过期条目顺手清掉。 */
    fun replay(callId: String): ToolExecution? {
        val entry = entries[callId] ?: return null
        if (clock() - entry.at > ttlMs) {
            entries.remove(callId, entry)
            return null
        }
        return entry.result
    }

    /** 执行前失败不写入，避免重试被旧的失败结果挡住。 */
    fun remember(callId: String, result: ToolExecution) {
        val error = (result.content["error"] as? JsonPrimitive)?.contentOrNull
        if (!PhoneErrorCodes.cacheable(error)) return
        purge()
        entries[callId] = Entry(result, clock())
    }

    fun size(): Int = entries.size

    private fun purge() {
        val now = clock()
        entries.entries.removeIf { now - it.value.at > ttlMs }
    }

    companion object {
        const val DEFAULT_TTL_MS: Long = 10 * 60_000L
        /** callId 允许的字符与长度，防止被当成任意键撑爆内存。 */
        val CALL_ID = Regex("[A-Za-z0-9._:\\-]{1,256}")
    }
}