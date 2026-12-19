package com.meixu6693.dshdeck.core.harness

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * 插件启动时协商用的能力描述（设计 §9 的 phone_capabilities）：
 * 插件据此知道自己该暴露哪些工具、协议版本是否兼容。
 */
object PhoneCapabilities {
    /** 协议版本；新增工具不升版本，改参数或语义才升。 */
    const val SCHEMA_VERSION = 1
    const val ANDROID_USE_VERSION = 3

    fun payload(tools: List<String>, appVersion: String = ""): JsonObject = buildJsonObject {
        put("schemaVersion", SCHEMA_VERSION)
        put("androidUseVersion", ANDROID_USE_VERSION)
        putJsonArray("tools") { tools.sorted().forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
        if (appVersion.isNotBlank()) put("appVersion", appVersion)
    }
}
