package com.meixu6693.dshdeck.core.harness

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** The Android provider has one input surface. The raw SDK endpoint is separate. */
object PhoneCapabilities {
    const val SCHEMA_VERSION = 1
    val observations = setOf("phone_observe", "phone_screenshot", "phone_list_elements")
    val inputs = setOf("phone_tap", "phone_scroll", "phone_type_text", "phone_clear_text", "phone_back")
    val actions = inputs + setOf("phone_launch_app", "hand_to_user")
    val appTools = observations + inputs + "phone_launch_app"
    val webTools = appTools + setOf("phone_list_apps", "hand_to_user")

    fun payload(tools: List<String>, appVersion: String = ""): JsonObject = buildJsonObject {
        put("schemaVersion", SCHEMA_VERSION)
        put("errorCatalogVersion", PhoneErrorCatalog.version)
        putJsonArray("tools") { tools.sorted().forEach { add(JsonPrimitive(it)) } }
        if (appVersion.isNotBlank()) put("appVersion", appVersion)
    }
}
