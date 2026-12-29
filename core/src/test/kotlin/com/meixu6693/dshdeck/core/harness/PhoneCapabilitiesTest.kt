package com.meixu6693.dshdeck.core.harness

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PhoneCapabilitiesTest {
    @Test fun windowCaptureAndInputAreIndependent() {
        assertEquals(setOf("phone_observe", "phone_screenshot"),
            PhoneCapabilities.webTools - PhoneCapabilities.withoutCapture)
        assertEquals(PhoneCapabilities.inputs, PhoneCapabilities.withoutCapture.intersect(PhoneCapabilities.inputs))
        assertEquals(setOf("phone_list_elements"),
            PhoneCapabilities.withoutCapture.intersect(PhoneCapabilities.observations))
        assertEquals(emptySet<String>(), PhoneCapabilities.readOnlyWindow.intersect(PhoneCapabilities.inputs))
    }

    @Test fun connectedHelperIsDistinctFromAuthorizationOrPairing() {
        fun status(mode: String, connected: Boolean = false, recoverable: Boolean = false, root: Boolean = false) =
            PhoneCapabilities.terminalStatus(mode, connected, recoverable, root)
        val bound = status("helper", connected = true, recoverable = true)
        assertEquals("available", bound["state"]!!.jsonPrimitive.content)
        assertEquals("recoverable", status("helper", recoverable = true)["state"]!!.jsonPrimitive.content)
        assertEquals("unavailable", status("helper")["state"]!!.jsonPrimitive.content)
        assertEquals("off", status("off", connected = true)["state"]!!.jsonPrimitive.content)
        assertEquals("unavailable", status("root", connected = true)["state"]!!.jsonPrimitive.content)
        assertEquals("available", status("root", root = true)["state"]!!.jsonPrimitive.content)
        assertEquals(setOf("state"), bound.keys)
        assertEquals(bound, PhoneCapabilities.payload(emptyList(), terminal = bound)["androidTerminal"])
        assertFalse(PhoneCapabilities.payload(emptyList()).containsKey("androidTerminal"))
    }

    @Test
    fun `payload lists tools sorted with a schema version`() {
        val payload = PhoneCapabilities.payload(listOf("phone_tap", "phone_observe"), appVersion = "1.2.3")
        assertEquals(1, payload["schemaVersion"]!!.jsonPrimitive.content.toInt())
        assertEquals(1, payload["errorCatalogVersion"]!!.jsonPrimitive.content.toInt())
        assertFalse(payload.containsKey("androidUseVersion"))
        assertEquals(
            listOf("phone_observe", "phone_tap"),
            payload["tools"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals("1.2.3", payload["appVersion"]!!.jsonPrimitive.content)
    }

    @Test
    fun `app version is omitted when unknown`() {
        val payload = PhoneCapabilities.payload(listOf("phone_tap"))
        assertEquals(null, payload["appVersion"])
    }
}
