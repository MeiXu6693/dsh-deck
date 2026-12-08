package com.meixu6693.dshdeck.core.cap.phone.grant

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneOwnershipTest {
    @Test
    fun `only one session owns the phone at a time`() {
        val phone = PhoneOwnership()
        val a = phone.claim("a")
        assertNotNull(a)
        assertNull(phone.claim("b"))
        assertEquals("a", phone.owner())
        a!!.close()
        assertNull(phone.owner())
        assertNotNull(phone.claim("b"))
    }

    @Test
    fun `a turn token keeps ownership after the call returns`() {
        val phone = PhoneOwnership()
        val a = phone.claim("a")!!
        assertEquals(true, phone.turn("a", "t1", acquire = true))
        a.close()
        assertEquals("a", phone.owner())
        assertNull(phone.claim("b"))
        assertEquals(true, phone.turn("a", "t1", acquire = false))
        assertNull(phone.owner())
    }

    @Test
    fun `manual control blocks other sessions`() {
        val blocked = java.util.concurrent.atomic.AtomicBoolean(false)
        val phone = PhoneOwnership(blocked = { _ -> blocked.get() })
        blocked.set(true)
        assertNull(phone.claim("a"))
        blocked.set(false)
        assertNotNull(phone.claim("a"))
    }

    @Test
    fun `a dead owner is reclaimed without waiting`() = runTest {
        val alive = mutableSetOf("a.1")
        val phone = PhoneOwnership(alive = { it in alive })
        phone.claim("a.1")
        alive.clear()
        phone.claim("b.2")!!.use { assertEquals("b.2", phone.owner()) }
    }

    fun `waiting session takes over as soon as the owner releases`() = runTest {
        val phone = PhoneOwnership()
        val a = phone.claim("a")!!
        var prompted = 0
        val waiting = async { phone.await("b") { prompted++ } }
        delay(50)
        assertEquals(1, prompted)
        a.close()
        val lease = withTimeout(2_000) { waiting.await() }
        assertNotNull(lease)
        assertEquals("b", phone.owner())
    }

    @Test
    fun `takeover hands the phone over without the owner releasing`() = runTest {
        val phone = PhoneOwnership()
        phone.claim("a")!!
        val waiting = async { phone.await("b") {} }
        delay(50)
        assertEquals("a", phone.owner())
        phone.grantTakeover("b")
        val lease = withTimeout(2_000) { waiting.await() }
        assertNotNull(lease)
        assertEquals("b", phone.owner())
    }

    @Test
    fun `the preempted session has to wait next time`() = runTest {
        val phone = PhoneOwnership()
        phone.claim("a")!!
        val b = async { phone.await("b") {} }
        delay(30)
        phone.grantTakeover("b")
        b.await()
        assertEquals("b", phone.owner())
        var prompted = false
        val again = async { phone.await("a") { prompted = true } }
        delay(50)
        assertEquals(true, prompted)
        assertNull(phone.claim("a"))
        again.cancel()
    }
}