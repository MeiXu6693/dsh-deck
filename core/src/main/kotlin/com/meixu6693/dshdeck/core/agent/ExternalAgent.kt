package com.meixu6693.dshdeck.core.agent

import com.meixu6693.dshdeck.core.action.ConfirmChoice
import com.meixu6693.dshdeck.core.assembly.HarnessPhoneTools
import com.meixu6693.dshdeck.core.model.ToolSpec
import com.meixu6693.dshdeck.core.safety.gate.ConfirmationRequest
import com.meixu6693.dshdeck.core.tool.ToolExecution
import kotlinx.serialization.json.JsonObject

/** A decision engine that owns its prompt loop. Deck owns the task, approvals and execution. */
fun interface ExternalAgent {
    suspend fun run(turn: ExternalTurn): TaskState
}

interface ExternalTurn {
    val prompt: String
    val tools: List<ToolSpec>
    fun preview(text: String)

    /** One external tool call worth showing as a work step; the default hides agents that do not stream steps. */
    fun activity(name: String, summary: String, failed: Boolean) {}

    suspend fun call(name: String, arguments: JsonObject): ToolExecution
    suspend fun approve(request: ConfirmationRequest): Boolean
    suspend fun choosePhonePermission(request: ConfirmationRequest): ConfirmChoice =
        if (approve(request)) ConfirmChoice.Once else ConfirmChoice.Deny
}

/** Candidate descriptions before the phone session has been allocated. */
fun harnessPhoneToolSpecs(): List<ToolSpec> = HarnessPhoneTools.all.map { it.def.spec() }
