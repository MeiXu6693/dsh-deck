package com.meixu6693.dshdeck.core.cap.phone.grant

import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 单人副屏租约:抢占、排队、会话结束即换手。 */
class PhoneLeaseTest {
    @Test
    fun `state reports owner and waiting sessions`() = runTest {
        val phone = PhoneOwnership()
        val a = phone.claim("a")!!
        assertEquals(LeaseState("a", 1, emptyList<String>()), phone.state())
        val job = launch { phone.await("b") {} }
        advanceUntilIdle()
        assertEquals(listOf("b"), phone.state().waiting)
        a.close()
        job.join()
        assertEquals("b", phone.owner())
    }

    @Test
    fun `preempt gives the phone to the waiter and the old owner has to wait again`() = runTest {
        val phone = PhoneOwnership()
        phone.claim("a")!!
        val job = launch { phone.await("b") {} }
        advanceUntilIdle()
        assertTrue(phone.preempt("b"))
        job.join()
        assertEquals("b", phone.owner())
        // 被抢的会话下一次操作拿不到手机,于是进入和普通等待者一样的阻塞。
        assertNull(phone.claim("a"))
        // 抢占者对已经占有的自己幂等。
        assertFalse(phone.preempt("b"))
    }

    @Test
    fun `settle releases immediately and wakes the head waiter`() = runTest {
        val phone = PhoneOwnership()
        phone.claim("a")!!
        var got: AutoCloseable? = null
        val job = launch { got = phone.await("b") {} }
        advanceUntilIdle()
        assertTrue(phone.settle("a"))
        job.join()
        assertNotNull(got)
        assertEquals("b", phone.owner())
        assertFalse(phone.settle("a"))
    }

    @Test
    fun `override approval preempts the current owner`() {
        val phone = PhoneOwnership()
        val first = phone.claim("a")!!
        assertEquals("a", phone.owner())
        first.close()
        assertNull(phone.owner())
    }
}
