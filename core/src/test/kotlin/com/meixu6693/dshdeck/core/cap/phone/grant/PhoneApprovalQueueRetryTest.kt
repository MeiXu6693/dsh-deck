package com.meixu6693.dshdeck.core.cap.phone.grant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/** agent 重试同一次调用时，pending 必须复用同一个 key，否则卡片点「允许」会报已失效。 */
class PhoneApprovalQueueRetryTest {
    private val target = PhoneTarget("com.miui.calculator", 0)

    @Test
    fun repeatedRequestKeepsTheSameKey() {
        val queue = PhoneApprovalQueue()
        val first = queue.request(PhoneCapabilityGroup.LAUNCH_APP, target, "s1", rememberable = true)
        val second = queue.request(PhoneCapabilityGroup.LAUNCH_APP, target, "s1", rememberable = true)
        assertEquals(first.key, second.key)
        assertEquals(1, queue.size())
    }

    @Test
    fun approveWorksAfterARetry() {
        val grants = PhoneGrantStore()
        val queue = PhoneApprovalQueue()
        queue.request(PhoneCapabilityGroup.LAUNCH_APP, target, "s1", rememberable = true)
        val retry = queue.request(PhoneCapabilityGroup.LAUNCH_APP, target, "s1", rememberable = true)
        assertNotNull(queue.approve(retry.key, grants, remember = false))
        assertEquals(0, queue.size())
    }
}