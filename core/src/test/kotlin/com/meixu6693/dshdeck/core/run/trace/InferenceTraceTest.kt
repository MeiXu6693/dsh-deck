package com.meixu6693.dshdeck.core.run.trace

import com.meixu6693.dshdeck.core.model.*
import com.meixu6693.dshdeck.core.tool.Verb
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class InferenceTraceTest {
    @Test fun protocolSpecificPrivateFieldsNeverEnterBodyFiles() {
        val cases = mapOf(
            InferenceProtocol.Chat to """{"messages":[{"role":"assistant","reasoning_content":"PRIVATE_THOUGHT","tool_calls":[{"id":"c","type":"function","function":{"name":"cmd","arguments":"{}"}}]},{"role":"tool","tool_call_id":"c","content":[{"type":"text","text":"{\"output\":\"PRIVATE_RESULT\"}","cache_control":{"type":"ephemeral"}}]}]}""",
            InferenceProtocol.Anthropic to """{"messages":[{"content":[{"type":"thinking","thinking":"PRIVATE_THOUGHT","signature":"PRIVATE_SIG"},{"type":"tool_use","id":"c","name":"cmd","input":{}},{"type":"tool_result","tool_use_id":"c","content":"{\"output\":\"PRIVATE_RESULT\"}"}]}]}""",
            InferenceProtocol.Gemini to """{"contents":[{"parts":[{"thoughtSignature":"PRIVATE_SIG","functionCall":{"name":"cmd","args":{}}},{"functionResponse":{"name":"cmd","response":{"content":"{\"output\":\"PRIVATE_RESULT\"}"}}}]}]}""",
        )
        for ((protocol, json) in cases) {
            val display = TracePayload.blocks(Json.parseToJsonElement(json).jsonObject, emptyList(), { Verb.PhoneCommand }, protocol)
                .joinToString { it.text }
            assertFalse(protocol.name, "PRIVATE_" in display)
        }
    }
}
