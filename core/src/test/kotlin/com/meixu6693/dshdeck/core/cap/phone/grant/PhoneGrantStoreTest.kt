package com.meixu6693.dshdeck.core.cap.phone.grant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneGrantStoreTest {
    private val store = PhoneGrantStore()
    private val target = PhoneTarget("com.example.app", user = 0)
    private val other = PhoneTarget("com.other.app", user = 0)

    private fun ask() = store.decide(PhoneCapabilityGroup.INPUT, target, "s1", PhoneSource.Web)

    @Test
    fun `first use asks`() {
        assertEquals(GrantDecision.Ask, ask())
    }

    @Test
    fun `allow always is remembered across sessions`() {
        store.allowAlways(PhoneCapabilityGroup.INPUT, target)
        assertEquals(GrantDecision.AllowAlways, ask())
        assertEquals(
            GrantDecision.AllowAlways,
            store.decide(PhoneCapabilityGroup.INPUT, target, "s2", PhoneSource.Sdk),
        )
    }

    @Test
    fun `allow once stays inside its session`() {
        store.allowOnce(PhoneCapabilityGroup.INPUT, target, "s1")
        assertEquals(GrantDecision.AllowOnce, ask())
        assertEquals(GrantDecision.Ask, store.decide(PhoneCapabilityGroup.INPUT, target, "s2", PhoneSource.Web))
    }

    @Test
    fun `denied apps stay denied until revoked`() {
        store.deny(PhoneCapabilityGroup.INPUT, target)
        assertEquals(GrantDecision.Deny, ask())
        store.revoke(target)
        assertEquals(GrantDecision.Ask, ask())
    }

    @Test
    fun `system commands always ask even after approval`() {
        store.allowAlways(PhoneCapabilityGroup.SYSTEM_COMMAND, target)
        assertEquals(
            GrantDecision.Ask,
            store.decide(PhoneCapabilityGroup.SYSTEM_COMMAND, target, "s1", PhoneSource.Web),
        )
    }

    @Test
    fun `system command app decision is saved for the settings page`() {
        store.allowAlways(PhoneCapabilityGroup.SYSTEM_COMMAND, target)
        assertTrue(store.grantedApps()[target].orEmpty().contains(PhoneCapabilityGroup.SYSTEM_COMMAND))
    }

    @Test
    fun `clear removes forced ask and restores the group mode`() {
        store.setGroupMode(PhoneCapabilityGroup.INPUT, GrantDecision.AllowAlways)
        store.forceAsk(PhoneCapabilityGroup.INPUT, target)
        store.clear(PhoneCapabilityGroup.INPUT, target)
        assertEquals(
            GrantDecision.AllowAlways,
            store.decide(PhoneCapabilityGroup.INPUT, target, "s1", PhoneSource.Web),
        )
    }

    @Test
    fun `scheduled tasks ask again unless the task itself is remembered`() {
        store.allowAlways(PhoneCapabilityGroup.INPUT, target)
        assertEquals(
            GrantDecision.Ask,
            store.decide(PhoneCapabilityGroup.INPUT, target, "s1", PhoneSource.Schedule, taskId = "t-1"),
        )
        store.rememberTask("t-1", PhoneCapabilityGroup.INPUT, target)
        assertEquals(
            GrantDecision.AllowAlways,
            store.decide(PhoneCapabilityGroup.INPUT, target, "s1", PhoneSource.Schedule, taskId = "t-1"),
        )
    }

    @Test
    fun `revoking one app keeps the other`() {
        store.allowAlways(PhoneCapabilityGroup.INPUT, target)
        store.allowAlways(PhoneCapabilityGroup.INPUT, other)
        store.revoke(target)
        assertEquals(
            GrantDecision.AllowAlways,
            store.decide(PhoneCapabilityGroup.INPUT, other, "s1", PhoneSource.Web),
        )
        assertEquals(GrantDecision.Ask, ask())
    }

    @Test
    fun `revoke all clears everything`() {
        store.allowAlways(PhoneCapabilityGroup.INPUT, target)
        store.rememberTask("t-1", PhoneCapabilityGroup.INPUT, target)
        store.revokeAll()
        assertEquals(GrantDecision.Ask, ask())
        assertEquals(0, store.rememberedTaskCount())
        assertFalse(ask() == GrantDecision.AllowAlways)
    }
}