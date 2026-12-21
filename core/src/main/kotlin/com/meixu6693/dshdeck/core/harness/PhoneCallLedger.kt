package com.meixu6693.dshdeck.core.harness

import com.meixu6693.dshdeck.core.tool.ToolExecution
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Only one interactive turn owns a device. Never retain screenshots, trees or action results. */
internal class PhoneCallLedger(val session: String, val token: String, val generation: Long) {
    private val actions = hashSetOf<String>()

    /** Reserve before dispatch, including during cancellation. Never evict a live turn's earlier actions. */
    @Synchronized fun reserve(id: String): Boolean = actions.size < 4096 && actions.add(id)

    fun completed(id: String, result: ToolExecution) {
        val error = (result.content["error"] as? JsonPrimitive)?.contentOrNull
        if (PhoneErrorCodes.beforeExecution(error)) synchronized(this) { actions.remove(id) }
    }

    companion object {
        val CALL_ID = Regex("[A-Za-z0-9._:-]{1,256}")
    }
}
