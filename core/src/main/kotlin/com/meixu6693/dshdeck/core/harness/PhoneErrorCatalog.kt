package com.meixu6693.dshdeck.core.harness

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * 电话工具错误的唯一目录，权威来源是本模块的 resources/phone-errors.json。
 * 错误码给程序判断，message/agentMessage 是给模型看的固定可执行说明；不要把页面文字拼进这些字段。
 */
internal object PhoneErrorCatalog {
    data class Entry(
        val category: String,
        val executed: JsonElement?,
        val retry: String?,
        val handoff: String?,
        val message: String,
        val reasons: Map<String, String>,
    )

    private val root: JsonObject by lazy {
        val text = checkNotNull(PhoneErrorCatalog::class.java.getResourceAsStream("/phone-errors.json")) {
            "missing phone-errors.json"
        }.bufferedReader(Charsets.UTF_8).use { it.readText() }
        Json.parseToJsonElement(text) as? JsonObject ?: error("phone-errors.json must be an object")
    }

    val version: Int
        get() = (root["version"] as? JsonPrimitive)?.intOrNull ?: error("phone-errors.json has no version")

    private val errors: Map<String, Entry> by lazy {
        val table = root["errors"] as? JsonObject ?: error("phone-errors.json has no errors table")
        table.mapValues { (code, raw) ->
            val item = raw as? JsonObject ?: error("phone error $code must be an object")
            Entry(
                category = (item["category"] as? JsonPrimitive)?.contentOrNull ?: "internal",
                executed = item["executed"],
                retry = (item["retry"] as? JsonPrimitive)?.contentOrNull,
                handoff = (item["handoff"] as? JsonPrimitive)?.contentOrNull,
                message = (item["message"] as? JsonPrimitive)?.contentOrNull
                    ?: error("phone error $code has no message"),
                reasons = (item["reasons"] as? JsonObject)?.mapValues { (_, value) ->
                    (value as? JsonPrimitive)?.contentOrNull ?: error("phone error $code has an invalid reason message")
                }.orEmpty(),
            )
        }
    }

    fun entry(code: String): Entry? = errors[code]

    fun message(code: String): String? = errors[code]?.message

    /** 给 MCP 错误结果补上正文与固定说明；agentMessage 是给 CUA 模型看的唯一可信文案。 */
    fun enrich(content: JsonObject): JsonObject {
        val code = (content["error"] as? JsonPrimitive)?.contentOrNull
            ?: (content["reason"] as? JsonPrimitive)?.contentOrNull
            ?: return content
        val entry = errors[code] ?: return content
        val reason = (content["reason"] as? JsonPrimitive)?.contentOrNull
        val message = entry.reasons[reason] ?: entry.message
        val replacements = buildMap<String, JsonElement> {
            put("message", JsonPrimitive(message))
            put("agentMessage", JsonPrimitive(message))
            if (content["executed"] == null && entry.executed != null) put("executed", entry.executed)
            if (content["retry"] == null && entry.retry != null) put("retry", JsonPrimitive(entry.retry))
            if (content["handoff"] == null && entry.handoff != null && entry.handoff != "none") {
                put("handoff", JsonPrimitive(entry.handoff))
            }
            if (content["category"] == null) put("category", JsonPrimitive(entry.category))
        }
        return if (replacements.isEmpty()) content else JsonObject(content + replacements)
    }
}
