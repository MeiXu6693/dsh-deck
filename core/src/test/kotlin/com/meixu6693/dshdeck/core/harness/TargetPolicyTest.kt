package com.meixu6693.dshdeck.core.harness

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Test

class TargetPolicyTest {
    private fun facts(
        authorized: Boolean = true,
        sameScope: Boolean = true,
        stable: Boolean = true,
        usable: Boolean = true,
        unoccluded: Boolean = true,
        sameMeaning: Boolean = true,
        unique: Boolean = true,
        sameContainer: Boolean = true,
        samePoint: Boolean = true,
        editable: Boolean = true,
    ) = TargetPolicy.Facts(
        authorized, sameScope, stable, usable, unoccluded,
        sameMeaning, unique, sameContainer, samePoint, editable,
    )

    @Test
    fun `fresh observation allows every action when facts pass`() {
        for (action in TargetPolicy.Action.values()) {
            assertEquals(TargetPolicy.Decision.CONTINUE, TargetPolicy.check(TargetPolicy.Basis.FRESH, action, facts()))
        }
    }

    @Test
    fun `post action basis only allows the documented combinations`() {
        assertEquals(
            TargetPolicy.Decision.CONTINUE,
            TargetPolicy.check(TargetPolicy.Basis.AFTER_SCROLL, TargetPolicy.Action.SCROLL, facts()),
        )
        assertEquals(
            TargetPolicy.Decision.CONTINUE,
            TargetPolicy.check(TargetPolicy.Basis.AFTER_SCROLL, TargetPolicy.Action.ELEMENT, facts()),
        )
        for (action in listOf(TargetPolicy.Action.COORDINATE, TargetPolicy.Action.DOUBLE, TargetPolicy.Action.SET_VALUE, TargetPolicy.Action.BACK)) {
            assertEquals(
                TargetPolicy.Decision.OBSERVE,
                TargetPolicy.check(TargetPolicy.Basis.AFTER_SCROLL, action, facts()),
            )
        }
        assertEquals(
            TargetPolicy.Decision.CONTINUE,
            TargetPolicy.check(TargetPolicy.Basis.AFTER_ELEMENT, TargetPolicy.Action.SCROLL, facts()),
        )
        for (action in listOf(TargetPolicy.Action.ELEMENT, TargetPolicy.Action.COORDINATE, TargetPolicy.Action.DOUBLE, TargetPolicy.Action.SET_VALUE, TargetPolicy.Action.BACK)) {
            assertEquals(
                TargetPolicy.Decision.OBSERVE,
                TargetPolicy.check(TargetPolicy.Basis.AFTER_ELEMENT, action, facts()),
            )
        }
    }

    @Test
    fun `authorization scope and uncertainty are hard stops`() {
        assertEquals(TargetPolicy.Decision.STOP, TargetPolicy.check(TargetPolicy.Basis.FRESH, TargetPolicy.Action.ELEMENT, facts(authorized = false)))
        assertEquals(TargetPolicy.Decision.STOP, TargetPolicy.check(TargetPolicy.Basis.FRESH, TargetPolicy.Action.ELEMENT, facts(sameScope = false)))
        assertEquals(TargetPolicy.Decision.STOP, TargetPolicy.check(TargetPolicy.Basis.UNCERTAIN, TargetPolicy.Action.ELEMENT, facts()))
        assertEquals(TargetPolicy.Decision.OBSERVE, TargetPolicy.check(TargetPolicy.Basis.NONE, TargetPolicy.Action.ELEMENT, facts()))
    }

    @Test
    fun `each device fact is a veto`() {
        assertEquals(TargetPolicy.Decision.OBSERVE, TargetPolicy.check(TargetPolicy.Basis.FRESH, TargetPolicy.Action.SCROLL, facts(stable = false)))
        assertEquals(TargetPolicy.Decision.OBSERVE, TargetPolicy.check(TargetPolicy.Basis.FRESH, TargetPolicy.Action.SCROLL, facts(usable = false)))
        assertEquals(TargetPolicy.Decision.OBSERVE, TargetPolicy.check(TargetPolicy.Basis.FRESH, TargetPolicy.Action.SCROLL, facts(unoccluded = false)))
        assertEquals(TargetPolicy.Decision.OBSERVE, TargetPolicy.check(TargetPolicy.Basis.FRESH, TargetPolicy.Action.SCROLL, facts(sameMeaning = false)))
        assertEquals(TargetPolicy.Decision.OBSERVE, TargetPolicy.check(TargetPolicy.Basis.FRESH, TargetPolicy.Action.SCROLL, facts(unique = false)))
        assertEquals(TargetPolicy.Decision.OBSERVE, TargetPolicy.check(TargetPolicy.Basis.FRESH, TargetPolicy.Action.SCROLL, facts(sameContainer = false)))
        assertEquals(TargetPolicy.Decision.OBSERVE, TargetPolicy.check(TargetPolicy.Basis.FRESH, TargetPolicy.Action.COORDINATE, facts(samePoint = false)))
        assertEquals(TargetPolicy.Decision.OBSERVE, TargetPolicy.check(TargetPolicy.Basis.FRESH, TargetPolicy.Action.SET_VALUE, facts(editable = false)))
    }

    @Test
    fun `after maps only confirmed progress and treats missing effects as unknown`() {
        assertEquals(TargetPolicy.Basis.AFTER_SCROLL, TargetPolicy.after(TargetPolicy.Action.SCROLL, TargetPolicy.Effect.CONFIRMED))
        assertEquals(TargetPolicy.Basis.AFTER_ELEMENT, TargetPolicy.after(TargetPolicy.Action.ELEMENT, TargetPolicy.Effect.CONFIRMED))
        assertEquals(TargetPolicy.Basis.NONE, TargetPolicy.after(TargetPolicy.Action.COORDINATE, TargetPolicy.Effect.CONFIRMED))
        assertEquals(TargetPolicy.Basis.NONE, TargetPolicy.after(TargetPolicy.Action.SCROLL, TargetPolicy.Effect.NO_PROGRESS))
        assertEquals(TargetPolicy.Basis.NONE, TargetPolicy.after(TargetPolicy.Action.SCROLL, TargetPolicy.Effect.SCOPE_CHANGED))
        assertEquals(TargetPolicy.Basis.UNCERTAIN, TargetPolicy.after(TargetPolicy.Action.SCROLL, TargetPolicy.Effect.UNKNOWN))
    }

    @Test
    fun `target mode parser validates version mode fields and tool match`() {
        val meta = buildJsonObject {
            putJsonObject("targetValidation") {
                put("version", 1)
                put("mode", "windows")
            }
        }
        assertEquals("windows", PhoneCapabilities.parseTargetMode(meta, "phone_list_elements"))
        assertEquals(null, PhoneCapabilities.parseTargetMode(null, "phone_list_elements"))
        assertEquals(null, PhoneCapabilities.parseTargetMode(buildJsonObject {}, "phone_list_elements"))
        val state = buildJsonObject {
            putJsonObject("targetValidation") { put("version", 1); put("mode", "state") }
        }
        assertEquals("state", PhoneCapabilities.parseTargetMode(state, "phone_list_elements"))
        val input = buildJsonObject {
            putJsonObject("targetValidation") { put("version", 1); put("mode", "input") }
        }
        for (tool in listOf("phone_tap", "phone_scroll", "phone_type_text", "phone_clear_text", "phone_back")) {
            assertEquals("input", PhoneCapabilities.parseTargetMode(input, tool))
        }
        val invalid = listOf(
            buildJsonObject { putJsonObject("targetValidation") { put("version", 2); put("mode", "windows") } },
            buildJsonObject { putJsonObject("targetValidation") { put("version", "1"); put("mode", "windows") } },
            buildJsonObject { putJsonObject("targetValidation") { put("version", 1); put("mode", "unknown") } },
            buildJsonObject { putJsonObject("targetValidation") { put("version", 1) } },
            buildJsonObject {
                putJsonObject("targetValidation") { put("version", 1); put("mode", "windows"); put("extra", true) }
            },
            buildJsonObject { put("targetValidation", "windows") },
            buildJsonObject { put("targetValidation", JsonPrimitive(1)) },
        )
        for (bad in invalid) {
            try {
                PhoneCapabilities.parseTargetMode(bad, "phone_list_elements")
                fail("expected target validation metadata rejection: $bad")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }
        try {
            PhoneCapabilities.parseTargetMode(meta, "phone_tap")
            fail("mode/tool mismatch must fail")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun `capabilities payload advertises exactly plugin target validation version one`() {
        val payload = PhoneCapabilities.payload(listOf("phone_list_elements"))
        assertEquals(1, (payload["targetValidationVersion"] as JsonPrimitive).content.toInt())
        assertEquals(1, (payload["schemaVersion"] as JsonPrimitive).content.toInt())
        assertFalse(payload.containsKey("androidUseVersion"))
    }
}
