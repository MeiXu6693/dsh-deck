package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.core.harness.AndroidUseMetadata
import com.meixu6693.dshdeck.core.tool.ToolExecution
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Window-only Android Use read. It never traverses the accessibility tree,
 * registers a snapshot, consumes an observation, or reports an image/tree.
 */
internal object AndroidUseWindowQuery {
    suspend fun queryWindows(
        expected: AndroidUseMetadata,
        readCurrent: suspend () -> AndroidUseMetadata?,
        valid: () -> Boolean,
    ): ToolExecution {
        if (!valid()) return failure("phone_permission_changed")
        val before = readCurrent() ?: return failure("phone_metadata_unavailable")
        scopeError(expected, before)?.let { return failure(it) }
        if (!valid()) return failure("phone_permission_changed")
        val after = readCurrent() ?: return failure("phone_metadata_unavailable")
        scopeError(expected, after)?.let { return failure(it) }
        if (!valid()) return failure("phone_permission_changed")
        val content = buildJsonObject {
            put("ok", true)
            putJsonArray("windows") {
                add(buildJsonObject {
                    put("windowId", expected.windowId)
                    put("appName", expected.packageName)
                    put("title", "")
                    put("bounds", expected.bounds.toJson())
                    put("isOnScreen", true)
                    put("onCurrentSpace", JsonNull)
                })
            }
        }
        return ToolExecution(content)
    }

    private fun scopeError(expected: AndroidUseMetadata, current: AndroidUseMetadata): String? = when {
        current.packageName != expected.packageName || current.user != expected.user ||
            current.displayId != expected.displayId || current.displayInstance != expected.displayInstance ->
            "phone_target_changed"
        !current.sameTarget(expected, requireWindow = true) -> "phone_screen_changed"
        else -> null
    }

    private fun failure(code: String) = ToolExecution(buildJsonObject {
        put("ok", false)
        put("error", code)
        put("counts_as_failure", false)
    })
}
