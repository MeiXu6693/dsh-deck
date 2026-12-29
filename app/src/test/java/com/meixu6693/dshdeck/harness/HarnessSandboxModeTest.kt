package com.meixu6693.dshdeck.harness

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Parsing contract for the host's sandbox-mode catalog. */
class HarnessSandboxModeTest {
    private fun parse(json: String): SandboxModeState =
        SandboxModeState.parse(Json.parseToJsonElement(json).jsonObject)

    @Test
    fun parsesObjectModesWithAvailabilityAndReason() {
        val state = parse(
            """
            {
              "mode": "workspace-write",
              "defaultMode": "read-only",
              "source": "session",
              "saved": true,
              "modesSource": "dsh",
              "modes": [
                { "id": "read-only", "available": true },
                { "id": "danger-full-access", "available": false, "reason": "no_unconfined_channel" }
              ]
            }
            """.trimIndent(),
        )

        assertEquals("workspace-write", state.mode)
        assertEquals("read-only", state.defaultMode)
        assertEquals("session", state.source)
        assertEquals("dsh", state.modesSource)
        assertTrue(state.saved)
        assertEquals(2, state.modes.size)
        assertEquals(SandboxModeOption("read-only", available = true, reason = null), state.modes[0])
        assertEquals(
            SandboxModeOption("danger-full-access", available = false, reason = "no_unconfined_channel"),
            state.modes[1],
        )
    }

    @Test
    fun unverifiedModesAreNeverEnabled() {
        val state = parse(
            """{"mode":"read-only","modes":["read-only",{"id":false},{"id":"unknown"},{"id":"new","available":"true"}]}""",
        )
        assertEquals(
            listOf(
                SandboxModeOption("unknown", available = false, reason = null),
                SandboxModeOption("new", available = false, reason = null),
            ),
            state.modes,
        )
    }

    @Test
    fun missingModesStaysEmptyInsteadOfInventingChoices() {
        val state = parse("""{ "mode": "read-only" }""")
        assertTrue(state.modes.isEmpty())
        assertNull(state.modesSource)
    }

    @Test
    fun unknownModeAndReasonSurviveParsing() {
        val state = parse(
            """{ "mode": "future-mode", "modes": [{ "id": "future-mode", "available": false, "reason": "some_new_code" }] }""",
        )
        assertEquals("future-mode", state.mode)
        assertEquals("some_new_code", state.modes.single().reason)
    }
}
