package com.meixu6693.dshdeck.core.cap.phone.grant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneGrantStorePersistenceTest {
    private val target = PhoneTarget("com.example.app", user = 0)
    private val other = PhoneTarget("com.other.app", user = 1)

    @Test
    fun `snapshot round trips global grants and remembered tasks`() {
        val first = PhoneGrantStore()
        first.allowAlways(PhoneCapabilityGroup.INPUT, target)
        first.deny(PhoneCapabilityGroup.OBSERVE, other)
        first.rememberTask("t-9", PhoneCapabilityGroup.LAUNCH_APP, target)
        val json = first.snapshot()

        val second = PhoneGrantStore()
        second.restore(json)
        assertEquals(
            GrantDecision.AllowAlways,
            second.decide(PhoneCapabilityGroup.INPUT, target, "s", PhoneSource.Web),
        )
        assertEquals(
            GrantDecision.Deny,
            second.decide(PhoneCapabilityGroup.OBSERVE, other, "s", PhoneSource.Web),
        )
        assertEquals(
            GrantDecision.AllowAlways,
            second.decide(PhoneCapabilityGroup.LAUNCH_APP, target, "s", PhoneSource.Schedule, taskId = "t-9"),
        )
    }

    @Test
    fun `once grants are not persisted`() {
        val first = PhoneGrantStore()
        first.allowOnce(PhoneCapabilityGroup.INPUT, target, "session-a")
        val second = PhoneGrantStore()
        second.restore(first.snapshot())
        assertEquals(
            GrantDecision.Ask,
            second.decide(PhoneCapabilityGroup.INPUT, target, "session-a", PhoneSource.Web),
        )
    }

    @Test
    fun `malformed snapshot is ignored instead of throwing`() {
        val store = PhoneGrantStore()
        store.restore("{not json")
        assertEquals(GrantDecision.Ask, store.decide(PhoneCapabilityGroup.INPUT, target, "s", PhoneSource.Web))
        store.restore(null)
        assertEquals(0, store.rememberedTaskCount())
    }

    @Test
    fun `unknown capability group entries are skipped`() {
        val store = PhoneGrantStore()
        store.restore("""{"allowed":[{"group":"TELEPORT","package":"com.example.app","user":0}]}""")
        assertEquals(GrantDecision.Ask, store.decide(PhoneCapabilityGroup.INPUT, target, "s", PhoneSource.Web))
        assertTrue(store.grantedApps().isEmpty())
    }

    @Test
    fun `granted apps groups by target for the settings page`() {
        val store = PhoneGrantStore()
        store.allowAlways(PhoneCapabilityGroup.INPUT, target)
        store.allowAlways(PhoneCapabilityGroup.OBSERVE, target)
        assertEquals(setOf(PhoneCapabilityGroup.INPUT, PhoneCapabilityGroup.OBSERVE), store.grantedApps()[target])
    }
}