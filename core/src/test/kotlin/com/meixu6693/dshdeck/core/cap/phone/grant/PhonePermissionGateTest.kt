package com.meixu6693.dshdeck.core.cap.phone.grant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhonePermissionGateTest {
    private val store = PhoneGrantStore()
    private val gate = PhonePermissionGate(store)
    private val target = PhoneTarget("com.example.app", 0)

    @Test
    fun `maps every frozen tool to a capability group`() {
        assertEquals(PhoneCapabilityGroup.OBSERVE, PhoneToolCatalog.groupOf("phone_observe"))
        assertEquals(PhoneCapabilityGroup.OBSERVE, PhoneToolCatalog.groupOf("phone_screenshot"))
        assertEquals(PhoneCapabilityGroup.INPUT, PhoneToolCatalog.groupOf("phone_tap"))
        assertEquals(PhoneCapabilityGroup.INPUT, PhoneToolCatalog.groupOf("phone_back"))
        assertEquals(PhoneCapabilityGroup.LAUNCH_APP, PhoneToolCatalog.groupOf("phone_launch_app"))
        assertEquals(PhoneCapabilityGroup.SYSTEM_COMMAND, PhoneToolCatalog.groupOf("phone_system_command"))
        assertNull(PhoneToolCatalog.groupOf("ask_user"))
        assertNull(PhoneToolCatalog.groupOf("hand_to_user"))
        assertNull(PhoneToolCatalog.groupOf("unknown_tool"))
    }

    @Test
    fun `untracked tools bypass the gate`() {
        assertNull(gate.check("hand_to_user", target, "s", PhoneSource.Web))
    }

    @Test
    fun `gate asks on first use and allows after the app was granted`() {
        assertEquals(GrantDecision.Ask, gate.check("phone_tap", target, "s", PhoneSource.Web))
        store.allowAlways(PhoneCapabilityGroup.INPUT, target)
        assertEquals(GrantDecision.AllowAlways, gate.check("phone_tap", target, "s", PhoneSource.Web))
    }

    @Test
    fun `system commands stay ask-only through the gate`() {
        store.allowAlways(PhoneCapabilityGroup.SYSTEM_COMMAND, target)
        assertEquals(GrantDecision.Ask, gate.check("phone_system_command", target, "s", PhoneSource.Web))
    }

    @Test
    fun `scheduled turns ask even when the app is globally allowed`() {
        store.allowAlways(PhoneCapabilityGroup.INPUT, target)
        assertEquals(
            GrantDecision.Ask,
            gate.check("phone_tap", target, "s", PhoneSource.Schedule, taskId = "t-1"),
        )
    }
}