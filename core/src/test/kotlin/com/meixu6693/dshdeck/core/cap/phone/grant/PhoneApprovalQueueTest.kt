package com.meixu6693.dshdeck.core.cap.phone.grant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneApprovalQueueTest {
    private val target = PhoneTarget("com.android.settings", 0)

    @Test
    fun `approving once allows exactly that session`() {
        val grants = PhoneGrantStore()
        val queue = PhoneApprovalQueue()
        val pending = queue.request(PhoneCapabilityGroup.INPUT, target, "c:workspace/session-1", rememberable = true)
        assertEquals(pending, queue.approve(pending.key, grants, remember = false))
        assertEquals(
            GrantDecision.AllowOnce,
            grants.decide(PhoneCapabilityGroup.INPUT, target, "c:workspace/session-1", PhoneSource.Web),
        )
        assertEquals(0, queue.size())
    }

    @Test
    fun `remembering grants the group to the app everywhere`() {
        val grants = PhoneGrantStore()
        val queue = PhoneApprovalQueue()
        val pending = queue.request(PhoneCapabilityGroup.OBSERVE, target, "s", rememberable = true)
        assertNotNull(queue.approve(pending.key, grants, remember = true))
        assertEquals(
            GrantDecision.AllowAlways,
            grants.decide(PhoneCapabilityGroup.OBSERVE, target, "another", PhoneSource.Web),
        )
    }

    @Test
    fun `a request that cannot be remembered only allows once`() {
        val grants = PhoneGrantStore()
        val queue = PhoneApprovalQueue()
        val pending = queue.request(PhoneCapabilityGroup.LAUNCH_APP, target, "s", rememberable = false)
        queue.approve(pending.key, grants, remember = true)
        assertEquals(
            GrantDecision.AllowOnce,
            grants.decide(PhoneCapabilityGroup.LAUNCH_APP, target, "s", PhoneSource.Web),
        )
    }

    @Test
    fun `declining denies and unknown keys do nothing`() {
        val grants = PhoneGrantStore()
        val queue = PhoneApprovalQueue()
        val pending = queue.request(PhoneCapabilityGroup.INPUT, target, "s", rememberable = true)
        queue.decline(pending.key, grants)
        assertEquals(GrantDecision.Deny, grants.decide(PhoneCapabilityGroup.INPUT, target, "s", PhoneSource.Web))
        assertNull(queue.approve(pending.key, grants, remember = false))
        assertNull(queue.decline(pending.key, grants))
    }

    @Test
    fun `stale requests expire`() {
        var now = 0L
        val queue = PhoneApprovalQueue(ttlMs = 1_000L, clock = { now })
        val pending = queue.request(PhoneCapabilityGroup.INPUT, target, "s", rememberable = true)
        now = 2_000L
        assertNull(queue.approve(pending.key, PhoneGrantStore(), remember = false))
    }
}