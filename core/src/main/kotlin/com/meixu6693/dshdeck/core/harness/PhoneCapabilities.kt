package com.meixu6693.dshdeck.core.harness

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * 插件启动时协商用的能力描述（设计 §9 的 phone_capabilities）：
 * 插件据此知道自己该暴露哪些工具、协议版本是否兼容。
 */
object PhoneCapabilities {
    /** 协议版本；新增工具不升版本，改参数或语义才升。 */
    const val SCHEMA_VERSION = 1
    const val ANDROID_USE_VERSION = 1
    const val TARGET_VALIDATION_VERSION = 1

    private val TARGET_TOOLS = mapOf(
        "windows" to setOf("phone_list_elements"),
        "state" to setOf("phone_list_elements"),
        "input" to setOf("phone_tap", "phone_scroll", "phone_type_text", "phone_clear_text", "phone_back"),
    )

    fun payload(tools: List<String>, appVersion: String = ""): JsonObject = buildJsonObject {
        put("schemaVersion", SCHEMA_VERSION)
        put("androidUseVersion", ANDROID_USE_VERSION)
        put("targetValidationVersion", TARGET_VALIDATION_VERSION)
        putJsonArray("tools") { tools.sorted().forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
        if (appVersion.isNotBlank()) put("appVersion", appVersion)
    }

    /**
     * Parse the plugin-internal target validation extension. Absence keeps the
     * legacy path; any malformed or mismatched field is rejected by the caller
     * as invalid_arguments instead of silently falling back.
     */
    fun parseTargetMode(meta: JsonObject?, tool: String): String? {
        if (meta == null || !meta.containsKey("targetValidation")) return null
        val raw = meta["targetValidation"] as? JsonObject
            ?: throw IllegalArgumentException("targetValidation must be an object")
        if (raw.keys != setOf("version", "mode")) throw IllegalArgumentException("targetValidation fields are invalid")
        val version = (raw["version"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
            ?: throw IllegalArgumentException("targetValidation version is invalid")
        if (version != TARGET_VALIDATION_VERSION) throw IllegalArgumentException("targetValidation version is unsupported")
        val mode = (raw["mode"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw IllegalArgumentException("targetValidation mode is invalid")
        if (tool !in TARGET_TOOLS[mode].orEmpty()) throw IllegalArgumentException("targetValidation mode does not match the tool")
        return mode
    }
}
