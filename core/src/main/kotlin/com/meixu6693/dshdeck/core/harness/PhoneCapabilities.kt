package com.meixu6693.dshdeck.core.harness

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** The Android provider has one input surface. The raw SDK endpoint is separate. */
object PhoneCapabilities {
    const val SCHEMA_VERSION = 1
    const val ACCESSIBILITY_DISCONNECTED = "accessibility_disconnected"
    val observations = setOf("phone_observe", "phone_screenshot", "phone_list_elements")
    val inputs = setOf("phone_tap", "phone_scroll", "phone_type_text", "phone_clear_text", "phone_back", "phone_press_key")
    val actions = inputs + setOf("phone_launch_app", "hand_to_user")
    val appTools = observations + inputs + "phone_launch_app"
    val webTools = appTools + setOf("phone_list_apps", "hand_to_user")
    val withoutCapture = webTools - setOf("phone_observe", "phone_screenshot")
    val discoverApps = setOf("phone_list_apps")
    val primaryApps = discoverApps + "phone_launch_app"
    val readOnlyWindow = primaryApps + "phone_list_elements"
    // Only these actions have an implementation scoped to the active application window.
    val basicControl = readOnlyWindow + setOf(
        "phone_tap", "phone_scroll", "phone_type_text", "phone_clear_text", "phone_back", "hand_to_user",
    )

    // DSH already captures through phone_observe with captureOnly and window metadata.
    // The external tool catalogue excludes standalone image verbs such as phone_screenshot.
    private val basicWithCapture = basicControl + "phone_observe"

    fun isBasicControl(tools: Set<String>) = tools == basicControl || tools == basicWithCapture

    fun primaryTools(
        mainScreen: Boolean, canLaunch: Boolean, canRead: Boolean, canControl: Boolean,
        canCaptureWindow: Boolean = false,
    ): Set<String> = when {
        !canLaunch -> emptySet()
        !mainScreen -> discoverApps
        canControl -> if (canCaptureWindow) basicWithCapture else basicControl
        canRead -> readOnlyWindow
        else -> primaryApps
    }

    /** A passive hint. Only opening a terminal can establish the actual UID. */
    fun terminalStatus(mode: String, connected: Boolean, recoverable: Boolean, rootEnabled: Boolean): JsonObject =
        buildJsonObject {
            put("state", when {
                mode == "off" -> "off"
                mode == "root" && rootEnabled -> "available"
                mode == "helper" && connected -> "available"
                mode == "helper" && recoverable -> "recoverable"
                else -> "unavailable"
            })
        }

    fun payload(tools: List<String>, appVersion: String = "", terminal: JsonObject? = null,
                focusedTextInsertion: Boolean = false, needsAccessibility: Boolean = false): JsonObject = buildJsonObject {
        put("schemaVersion", SCHEMA_VERSION)
        put("errorCatalogVersion", PhoneErrorCatalog.version)
        putJsonArray("tools") { tools.sorted().forEach { add(JsonPrimitive(it)) } }
        if ("phone_tap" in tools && "phone_list_elements" in tools) put("nativeClick", true)
        if (focusedTextInsertion && "phone_type_text" in tools) put("focusedTextInsertion", true)
        if (needsAccessibility && "phone_tap" !in tools) put("unavailableReason", ACCESSIBILITY_DISCONNECTED)
        if (terminal != null) put("androidTerminal", terminal)
        if (appVersion.isNotBlank()) put("appVersion", appVersion)
    }
}
