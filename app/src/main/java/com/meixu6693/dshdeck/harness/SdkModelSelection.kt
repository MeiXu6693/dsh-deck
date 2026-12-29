package com.meixu6693.dshdeck.harness

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The SDK process binds one DSH model route for its whole lifetime. */
@ConsistentCopyVisibility
internal data class SdkModelSelection private constructor(
    val provider: String,
    val model: String,
    val reasoningEffort: String?,
) {
    fun initializeParams(): JsonObject = buildJsonObject {
        put("cwd", "/workspace")
        put("provider", provider)
        put("model", model)
        reasoningEffort?.let { put("reasoningEffort", it) }
        put("approvalRequests", true)
    }

    companion object {
        fun parse(value: JsonObject): SdkModelSelection {
            fun field(name: String): String {
                val text = value[name] as? JsonPrimitive
                require(text != null && text.isString && text.content.isNotBlank()) {
                    "Invalid DSH model selection field: $name"
                }
                return text.content
            }
            return SdkModelSelection(
                field("provider"), field("model"),
                if ("reasoningEffort" in value) field("reasoningEffort") else null,
            )
        }
    }
}
