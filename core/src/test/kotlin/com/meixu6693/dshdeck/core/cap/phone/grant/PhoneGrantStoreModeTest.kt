package com.meixu6693.dshdeck.core.cap.phone.grant

import org.junit.Assert.assertEquals
import org.junit.Test

/** 能力组三态与应用四态的优先级：应用显式 > 能力组默认。 */
class PhoneGrantStoreModeTest {
    private val target = PhoneTarget("com.example.app", 0)
    private val group = PhoneCapabilityGroup.OBSERVE

    @Test
    fun groupAllowLetsAnyAppThrough() {
        val store = PhoneGrantStore()
        store.setGroupMode(group, GrantDecision.AllowAlways)
        assertEquals(GrantDecision.AllowAlways, store.decide(group, target, "s", PhoneSource.Web))
    }

    @Test
    fun groupDenyBlocksEverything() {
        val store = PhoneGrantStore()
        store.allowAlways(group, target)
        store.setGroupMode(group, GrantDecision.Deny)
        assertEquals(GrantDecision.Deny, store.decide(group, target, "s", PhoneSource.Web))
    }

    @Test
    fun appDenyBeatsGroupAllow() {
        val store = PhoneGrantStore()
        store.setGroupMode(group, GrantDecision.AllowAlways)
        store.deny(group, target)
        assertEquals(GrantDecision.Deny, store.decide(group, target, "s", PhoneSource.Web))
    }

    @Test
    fun appAskBeatsGroupAllow() {
        val store = PhoneGrantStore()
        store.setGroupMode(group, GrantDecision.AllowAlways)
        store.forceAsk(group, target)
        assertEquals(GrantDecision.Ask, store.decide(group, target, "s", PhoneSource.Web))
    }

    @Test
    fun defaultAskWithoutGrants() {
        val store = PhoneGrantStore()
        assertEquals(GrantDecision.Ask, store.decide(group, target, "s", PhoneSource.Web))
    }

    @Test
    fun snapshotRoundTripKeepsModesAndForcedAsk() {
        val store = PhoneGrantStore()
        store.setGroupMode(group, GrantDecision.AllowAlways)
        store.forceAsk(group, target)
        val raw = store.snapshot()
        val restored = PhoneGrantStore().also { it.restore(raw) }
        assertEquals(GrantDecision.AllowAlways, restored.groupMode(group))
        assertEquals(GrantDecision.Ask, restored.decide(group, target, "s", PhoneSource.Web))
    }

    @Test
    fun revokeClearsForcedAsk() {
        val store = PhoneGrantStore()
        store.forceAsk(group, target)
        store.revoke(target)
        store.setGroupMode(group, GrantDecision.AllowAlways)
        assertEquals(GrantDecision.AllowAlways, store.decide(group, target, "s", PhoneSource.Web))
    }
}