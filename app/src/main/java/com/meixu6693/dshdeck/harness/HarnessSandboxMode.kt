package com.meixu6693.dshdeck.harness

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One sandbox mode as DSH advertises it, with Deck's own enforceability verdict. */
internal data class SandboxModeOption(
    val id: String,
    val available: Boolean,
    val reason: String?,
)

/** Deployment default and per-session sandbox mode read back from DSH. */
internal data class SandboxModeState(
    val mode: String,
    val defaultMode: String?,
    val source: String?,
    val modes: List<SandboxModeOption>,
    val saved: Boolean,
    val modesSource: String? = null,
) {
    companion object {
        fun parse(json: JsonObject): SandboxModeState = SandboxModeState(
            mode = json.wireString("mode").orEmpty(),
            defaultMode = json.wireString("defaultMode"),
            source = json.wireString("source"),
            modes = (json["modes"] as? JsonArray)?.mapNotNull(::parseMode).orEmpty(),
            saved = json["saved"] == JsonPrimitive(true),
            modesSource = json.wireString("modesSource"),
        )

        private fun parseMode(element: JsonElement): SandboxModeOption? = when (element) {
            is JsonObject -> element.wireString("id")
                ?.takeIf { it.isNotBlank() }
                ?.let { id ->
                    SandboxModeOption(
                        id = id,
                        available = element["available"] == JsonPrimitive(true),
                        reason = element.wireString("reason"),
                    )
                }
            else -> null
        }
    }
}

internal object HarnessSandboxMode {
    suspend fun defaultSandboxMode(control: HarnessHostControl): SandboxModeState =
        SandboxModeState.parse(control.defaultSandboxMode())

    suspend fun setDefaultSandboxMode(control: HarnessHostControl, mode: String): SandboxModeState =
        SandboxModeState.parse(control.setDefaultSandboxMode(mode))
}

private fun JsonObject.wireString(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
