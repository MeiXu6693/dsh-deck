package com.meixu6693.dshdeck.core.harness

import com.meixu6693.dshdeck.core.device.shell.HelperSource
import com.meixu6693.dshdeck.core.device.shell.ShizukuPlatformState
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** The Android provider has one input surface. The raw SDK endpoint is separate. */
object PhoneCapabilities {
    const val SCHEMA_VERSION = 1
    val observations = setOf("phone_observe", "phone_screenshot", "phone_list_elements")
    val inputs = setOf("phone_tap", "phone_scroll", "phone_type_text", "phone_clear_text", "phone_back", "phone_press_key")
    val actions = inputs + setOf("phone_launch_app", "hand_to_user")
    val appTools = observations + inputs + "phone_launch_app"
    val webTools = appTools + setOf("phone_list_apps", "hand_to_user")
    val discoverApps = setOf("phone_list_apps")
    val primaryApps = discoverApps + "phone_launch_app"
    val readOnlyWindow = primaryApps + "phone_list_elements"

    /** Passive snapshot. Only a bound helper counts as connected. No shell
     * is opened to identify a UID. The terminal's greeting reports that. */
    fun terminalStatus(
        mode: String, source: HelperSource?, shizuku: ShizukuPlatformState,
        shizukuEnabled: Boolean, wirelessEnabled: Boolean, paired: Boolean, rootEnabled: Boolean,
    ): JsonObject = buildJsonObject {
        put("mode", when (mode) { "off", "helper", "root" -> mode; else -> "unknown" })
        put("helper", when (source) {
            HelperSource.Shizuku -> "shizuku"
            HelperSource.WirelessDebugging -> "adb"
            HelperSource.Legacy -> "shell"
            HelperSource.Root -> "root-shell"
            null -> "none"
        })
        put("shizuku", when {
            source == HelperSource.Shizuku -> "connected"
            !shizukuEnabled -> "disabled"
            !shizuku.installed -> "unavailable"
            !shizuku.running -> "stopped"
            !shizuku.permissionGranted -> "unauthorized"
            else -> "authorized"
        })
        put("adb", when {
            source == HelperSource.WirelessDebugging -> "connected"
            !wirelessEnabled -> "disabled"
            paired -> "paired"
            else -> "unpaired"
        })
        put("rootEnabled", rootEnabled)
        // Passive hint only. Opening a terminal still validates the live Binder and UID.
        put("helperRecovery", mode == "helper" && source == null &&
            (shizukuEnabled && shizuku.ready || wirelessEnabled && paired || rootEnabled))
    }

    fun payload(tools: List<String>, appVersion: String = "", terminal: JsonObject? = null,
                focusedTextInsertion: Boolean = false): JsonObject = buildJsonObject {
        put("schemaVersion", SCHEMA_VERSION)
        put("errorCatalogVersion", PhoneErrorCatalog.version)
        putJsonArray("tools") { tools.sorted().forEach { add(JsonPrimitive(it)) } }
        if (focusedTextInsertion && "phone_type_text" in tools) put("focusedTextInsertion", true)
        if (terminal != null) put("androidTerminal", terminal)
        if (appVersion.isNotBlank()) put("appVersion", appVersion)
    }
}
