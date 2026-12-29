package com.meixu6693.dshdeck.harness

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SdkModelSelectionTest {
    private fun selection(json: String) = SdkModelSelection.parse(Json.parseToJsonElement(json).jsonObject)

    @Test fun sdkHandshakeUsesOnlyTheSelectedRouteAndApprovalContract() {
        val selected = selection("""{"provider":"custom","model":"demo","apiKey":"ignored","approvalRequests":false}""")
        assertEquals(
            Json.parseToJsonElement("""{"cwd":"/workspace","provider":"custom","model":"demo","approvalRequests":true}"""),
            selected.initializeParams(),
        )
    }

    @Test fun reasoningEffortTravelsWithTheModel() {
        val selected = selection("""{"provider":"custom","model":"demo","reasoningEffort":"high"}""")
        assertEquals(
            Json.parseToJsonElement(
                """{"cwd":"/workspace","provider":"custom","model":"demo","reasoningEffort":"high","approvalRequests":true}""",
            ),
            selected.initializeParams(),
        )
    }

    @Test fun incompleteOrMalformedSelectionsHaveNoSilentFallback() {
        for (value in listOf(
            """{"model":"demo"}""", """{"provider":"custom"}""",
            """{"provider":" ","model":"demo"}""", """{"provider":"custom","model":false}""",
            """{"provider":123,"model":"demo"}""", """{"provider":"custom","model":"demo","reasoningEffort":null}""",
        )) assertThrows(IllegalArgumentException::class.java) { selection(value) }
    }
}
