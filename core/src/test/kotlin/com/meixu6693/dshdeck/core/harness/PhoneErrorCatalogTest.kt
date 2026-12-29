package com.meixu6693.dshdeck.core.harness

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneErrorCatalogTest {
    @Test
    fun `window changes cannot claim backgrounding or prescribe task termination`() {
        for (code in listOf("phone_target_changed", "TARGET_MISMATCH", "phone_screen_changed",
            "phone_metadata_unavailable", "phone_app_not_ready", "manual_control_changed")) {
            val message = checkNotNull(PhoneErrorCatalog.message(code)).lowercase()
            assertTrue(code, listOf("foreground", "stop and report", "app.getwindows", "cua.getapp").none { it in message })
        }
        val session = PhoneErrorCodes.normalizeContent(buildJsonObject { put("error", "phone_unavailable_for_session") })
        assertEquals("phone_setup_required", session["error"]!!.jsonPrimitive.content)
        assertEquals(PhoneErrorCatalog.message("phone_unavailable_for_session"),
            PhoneErrorCatalog.enrich(session)["agentMessage"]!!.jsonPrimitive.content)
    }

    private val phoneCodes = listOf(
        PhoneErrorCodes.APP_UNREACHABLE,
        PhoneErrorCodes.APP_NOT_READY,
        PhoneErrorCodes.PLUGIN_DISABLED,
        PhoneErrorCodes.SETUP_REQUIRED,
        PhoneErrorCodes.PERMISSION_DENIED,
        PhoneErrorCodes.PERMISSION_CHANGED,
        PhoneErrorCodes.PERMISSION_REQUIRED,
        PhoneErrorCodes.SCREEN_CHANGED,
        PhoneErrorCodes.EXECUTION_UNCONFIRMED,
        PhoneErrorCodes.RECOVERY_NEEDS_USER,
        PhoneErrorCodes.TARGET_CHANGED,
        PhoneErrorCodes.REF_EXPIRED,
        PhoneErrorCodes.IN_FLIGHT,
        PhoneErrorCodes.IN_USE,
        PhoneErrorCodes.UNSUPPORTED,
        PhoneErrorCodes.INVALID_ARGUMENTS,
        "approval_unavailable", "confirmation_required", "confirmation_mismatch", "confirmation_declined",
        "guard_stopped", "guard_warning", "own_app", "target_unresolved", "screen_changed_during_lock",
        "no_app_open", "phone_metadata_unavailable", "phone_connection_lost",
        "phone_screenshot_unavailable", "deck_mcp_internal_error", "handoff_already_pending",
        "invalid_handoff_id",
    )

    @Test
    fun `every phone error code has a fixed actionable message`() {
        for (code in phoneCodes) {
            val entry = PhoneErrorCatalog.entry(code)
            assertNotNull("missing catalog entry for $code", entry)
            assertTrue("empty message for $code", entry!!.message.isNotBlank())
            assertTrue("message too short for $code", entry.message.length > 30)
        }
        assertTrue(PhoneErrorCatalog.version >= 1)
    }

    @Test
    fun `mcp enrichment uses the fixed catalog message and adds the agent message`() {
        val raw = buildJsonObject {
            put("ok", false)
            put("error", "approval_unavailable")
            put("message", "approval_unavailable")
        }
        val enriched = PhoneErrorCatalog.enrich(raw)
        assertEquals(PhoneErrorCatalog.message("approval_unavailable"), enriched["message"]!!.jsonPrimitive.content)
        assertEquals(PhoneErrorCatalog.message("approval_unavailable"), enriched["agentMessage"]!!.jsonPrimitive.content)
        assertEquals("false", enriched["executed"].toString())
        assertEquals("\"payment\"", enriched["handoff"].toString())

        val explicit = buildJsonObject {
            put("ok", false)
            put("error", "phone_setup_required")
            put("message", "phone control is not connected")
            put("reason", "not_connected")
        }
        val setup = PhoneErrorCatalog.enrich(explicit)
        assertEquals(
            PhoneErrorCatalog.entry("phone_setup_required")!!.reasons["not_connected"],
            setup["message"]!!.jsonPrimitive.content,
        )
        assertEquals(setup["message"], setup["agentMessage"])
        assertTrue(setup["message"]!!.jsonPrimitive.content.contains("Phone control is not connected"))
    }

    @Test
    fun `read only windows and unsupported controls explain what the agent should do`() {
        for ((code, reason, hint) in listOf(
            Triple("phone_setup_required", "accessibility_required", "无障碍"),
            Triple("unsupported", "no_clickable_control", "接管"),
            Triple("unsupported", "system_input_required", "useSystemInput:true"),
            Triple("unsupported", "no_scroll_action", "边界"),
        )) {
            val result = PhoneErrorCatalog.enrich(buildJsonObject {
                put("ok", false)
                put("error", code)
                put("reason", reason)
            })
            assertTrue(result["agentMessage"]!!.jsonPrimitive.content.contains(hint))
            assertEquals("false", result["executed"].toString())
        }
    }
}
