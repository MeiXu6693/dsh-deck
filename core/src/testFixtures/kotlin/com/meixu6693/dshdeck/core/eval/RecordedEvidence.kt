package com.meixu6693.dshdeck.core.eval

import com.meixu6693.dshdeck.core.run.record.RunEvent
import com.meixu6693.dshdeck.core.tool.ToolIndex
import com.meixu6693.dshdeck.core.tool.Verb
import com.meixu6693.dshdeck.core.safety.verify.EvidenceLedger
import com.meixu6693.dshdeck.core.run.record.Redactor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** 评测只使用已脱敏并编号的观察记录，不从任意工具输出推断证据。 */
internal object RecordedEvidence {
    fun ledger(events: List<RunEvent>, tools: ToolIndex): EvidenceLedger {
        val l = EvidenceLedger()
        for (e in events) when (e) {
            is RunEvent.ModelReply -> typed(e, tools)?.let(l::noteTyped)
            is RunEvent.State -> if (e.name == TAKEOVER_STATE) l.noteTakeover()
            is RunEvent.Observed -> if (e.id > 0) l.restore(e.observation())
            else -> Unit
        }
        return l
    }

    /** 这次回复打进输入框的字(运行记录里打了码的不算)。 */
    private fun typed(e: RunEvent.ModelReply, tools: ToolIndex): String? =
        if (tools.verb(e.tool) == Verb.TypeText) obj(e.argsJson.orEmpty())?.s("text")?.takeIf { it != Redactor.MASK } else null

    private const val TAKEOVER_STATE = "waiting_takeover"

    private fun obj(s: String): JsonObject? = runCatching { Json.parseToJsonElement(s) as? JsonObject }.getOrNull()
    private fun JsonObject.s(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
}
