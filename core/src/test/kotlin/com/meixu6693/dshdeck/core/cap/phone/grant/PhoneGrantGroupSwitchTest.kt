package com.meixu6693.dshdeck.core.cap.phone.grant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneGrantGroupSwitchTest {
    private val store = PhoneGrantStore()
    private val target = PhoneTarget("com.example.app")

    @Test
    fun `disabling a group denies even previously allowed apps`() {
        store.allowAlways(PhoneCapabilityGroup.INPUT, target)
        store.setGroupEnabled(PhoneCapabilityGroup.INPUT, false)
        assertEquals(
            GrantDecision.Deny,
            store.decide(PhoneCapabilityGroup.INPUT, target, "s", PhoneSource.Web),
        )
        store.setGroupEnabled(PhoneCapabilityGroup.INPUT, true)
        assertEquals(
            GrantDecision.AllowAlways,
            store.decide(PhoneCapabilityGroup.INPUT, target, "s", PhoneSource.Web),
        )
    }

    @Test
    fun `groups are independent`() {
        store.setGroupEnabled(PhoneCapabilityGroup.OBSERVE, false)
        assertFalse(store.isGroupEnabled(PhoneCapabilityGroup.OBSERVE))
        assertTrue(store.isGroupEnabled(PhoneCapabilityGroup.INPUT))
        assertEquals(
            GrantDecision.Ask,
            store.decide(PhoneCapabilityGroup.INPUT, target, "s", PhoneSource.Web),
        )
    }

    @Test
    fun `disabled groups survive snapshot round trip`() {
        store.setGroupEnabled(PhoneCapabilityGroup.LAUNCH_APP, false)
        val restored = PhoneGrantStore()
        restored.restore(store.snapshot())
        assertFalse(restored.isGroupEnabled(PhoneCapabilityGroup.LAUNCH_APP))
        assertEquals(
            GrantDecision.Deny,
            restored.decide(PhoneCapabilityGroup.LAUNCH_APP, target, "s", PhoneSource.Web),
        )
    }
}