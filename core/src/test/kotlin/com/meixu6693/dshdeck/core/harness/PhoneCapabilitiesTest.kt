package com.meixu6693.dshdeck.core.harness

import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PhoneCapabilitiesTest {
    @Test fun connectedHelperIsDistinctFromAuthorizationOrPairing() {
        val authorized = com.meixu6693.dshdeck.core.device.shell.ShizukuPlatformState(true, true, true)
        fun snapshot(source: com.meixu6693.dshdeck.core.device.shell.HelperSource?) =
            PhoneCapabilities.terminalStatus("off", source, authorized, true, true, true, false)
        assertEquals("authorized", snapshot(null)["shizuku"]!!.jsonPrimitive.content)
        assertEquals("paired", snapshot(null)["adb"]!!.jsonPrimitive.content)
        assertEquals("none", snapshot(null)["helper"]!!.jsonPrimitive.content)
        val bound = snapshot(com.meixu6693.dshdeck.core.device.shell.HelperSource.Shizuku)
        assertEquals("shizuku", bound["helper"]!!.jsonPrimitive.content)
        assertEquals("connected", bound["shizuku"]!!.jsonPrimitive.content)
        assertEquals("off", bound["mode"]!!.jsonPrimitive.content)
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
