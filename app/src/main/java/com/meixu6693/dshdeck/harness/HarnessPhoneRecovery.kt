package com.meixu6693.dshdeck.harness

import android.content.Context
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.core.agent.ExternalTurn
import com.meixu6693.dshdeck.core.safety.gate.ConfirmationRequest
import com.meixu6693.dshdeck.core.safety.gate.IrrevAction
import com.meixu6693.dshdeck.core.tool.ToolExecution
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Durable marker for a phone action whose result had not been read when Android stopped. */
internal class HarnessPhoneRecovery(
    private val context: Context,
    private val session: String,
    private val turn: ExternalTurn,
) {
    private val journal = context.getSharedPreferences("harness-phone-actions", Context.MODE_PRIVATE)
    private var recovery = journal.getString(session, null)
    val needsReadback: Boolean get() = recovery != null
    private var readDuringRecovery = false

    suspend fun call(name: String, arguments: JsonObject): ToolExecution {
        val observing = name == observe || name == listElements
        if (recovery != null) {
            if (observing || (name in mutations && !readDuringRecovery)) return inspect()
            if (name in mutations) {
                val approval = ConfirmationRequest(
                    IrrevAction.other,
                    context.getString(R.string.harness_phone_recovery_title),
                    context.getString(R.string.harness_phone_recovery_confirm),
                    null,
                    context.packageName,
                )
                if (!turn.approve(approval)) return unavailable("phone_recovery_needs_user")
                recovery = null
            }
        }
        if (name in mutations && !journal.edit().putString(session, name).commit()) {
            return unavailable("phone_action_journal_unavailable")
        }
        val result = turn.call(name, arguments)
        if (observing && result.readable() && journal.contains(session)) journal.edit().remove(session).commit()
        return result
    }

    private suspend fun inspect(): ToolExecution {
        val observation = turn.tools.firstOrNull { it.name == observe || it.name == listElements }?.name
            ?: return unavailable("phone_recovery_needs_user")
        val page = turn.call(observation, JsonObject(emptyMap()))
        readDuringRecovery = page.readable()
        if (!readDuringRecovery && turn.tools.any { it.name == "hand_to_user" }) {
            turn.call("hand_to_user", buildJsonObject {
                put("reason", "other")
                put("message", context.getString(R.string.harness_phone_recovery_takeover))
            })
        }
        return page.with(content = buildJsonObject {
            for ((key, value) in page.content) put(key, value)
            put("ok", false)
            put("error", if (readDuringRecovery) "phone_recovery_inspected" else "phone_recovery_needs_user")
            put("instruction", "The previous Android action may have already happened. Check the actual page above. " +
                "If it shows success, finish without repeating the action. If it does not settle the result, ask the user to check.")
        })
    }

    private fun ToolExecution.readable(): Boolean = content["ok"] == JsonPrimitive(true) &&
        (content["currentApp"] as? JsonPrimitive)?.isString == true &&
        content["readable"] != JsonPrimitive(false) && content["protected"] != JsonPrimitive(true) &&
        content["screenChangedDuringRead"] != JsonPrimitive(true) && content["captureError"] == null

    private fun unavailable(error: String) = ToolExecution(buildJsonObject {
        put("ok", false)
        put("error", error)
    })

    private companion object {
        const val observe = "phone_observe"
        const val listElements = "phone_list_elements"
        val mutations = setOf("phone_launch_app", "phone_tap", "phone_type_text", "phone_clear_text", "phone_scroll", "phone_swipe", "phone_back")
    }
}
