package com.meixu6693.dshdeck.core.cap.phone.grant

import kotlinx.coroutines.CoroutineStart.UNDISPATCHED
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneLeaseTest {
    @Test fun aStaleOrDuplicateCloseCannotReleaseTheNextLease() {
        val phone = PhoneControl()
        val stale = phone.claim("a")!!
        assertTrue(phone.settle("a"))
        val first = phone.claim("a")!!
        val second = phone.claim("a")!!
        stale.close()
        first.close()
        first.close()
        assertNull(phone.claim("b"))
        second.close()
        assertNull(phone.owner())
    }

    @Test fun releaseDuringThePromptIsNotLost() = runTest {
        val phone = PhoneControl()
        val a = phone.claim("a")!!
        withTimeout(1_000) { phone.await("b") { a.close() } }!!.close()
        assertNull(phone.owner())
    }

    @Test fun turnAndManualGateReleasesWakeBlockedSessions() = runTest {
        val phone = PhoneControl()
        assertTrue(phone.turn("a", "turn", true))
        val waiter = async(start = UNDISPATCHED) { phone.await("b") {} }
        assertEquals(listOf("b"), phone.snapshot().waiting)
        assertTrue(phone.turn("a", "turn", false))
        withTimeout(1_000) { waiter.await() }!!.close()

        phone.setRunGate("a", PhoneControl.RunGate.Manual)
        val blocked = async(start = UNDISPATCHED) { phone.await("b") {} }
        assertNull(phone.takeoverId("b"))
        assertFalse(phone.preempt("b", "none"))
        phone.clearRunGate("a")
        withTimeout(1_000) { blocked.await() }!!.close()
    }

    @Test fun onlyTheSelectedWaiterCanTakeOverAndOnlyWhileWaiting() = runTest {
        val phone = PhoneControl()
        val a = phone.claim("a")!!
        val b = async(start = UNDISPATCHED) { phone.await("b") {} }
        val c = async(start = UNDISPATCHED) { phone.await("c") {} }
        val request = phone.takeoverId("c")!!
        assertFalse(phone.preempt("d", request))
        assertTrue(phone.preempt("c", request))
        a.close()
        val selected = withTimeout(1_000) { c.await() }!!
        assertEquals("c", phone.owner())
        assertFalse(b.isCompleted)
        selected.close()
        withTimeout(1_000) { b.await() }!!.close()
        assertFalse(phone.preempt("c", request))
        assertNull(phone.owner())
    }

    @Test fun cancellingAfterPreemptionReleasesTheReservation() = runTest {
        val phone = PhoneControl()
        phone.claim("a")!!
        val waiting = async(start = UNDISPATCHED) { phone.await("b") {} }
        assertTrue(phone.preempt("b", phone.takeoverId("b")!!))
        waiting.cancel()
        waiting.join()
        assertTrue(phone.snapshot().waiting.isEmpty())
        assertNull(phone.owner())
    }

    @Test fun aDeadOwnerCanBeReclaimedButAReservedWebTurnSurvivesBetweenCalls() {
        val phone = PhoneControl(alive = { false })
        phone.claim("a")!!
        val call = phone.claim("b")!!
        assertTrue(phone.turn("b", "turn", true))
        call.close()
        assertNull(phone.claim("a"))
        assertTrue(phone.turn("b", "turn", false))
        assertNull(phone.owner())
    }

    @Test fun closingAHostCancelsOnlyItsOwnWaiters() = runTest {
        val phone = PhoneControl()
        val current = phone.claim("host.a")!!
        val b = async(start = UNDISPATCHED) { phone.await("host.b") {} }
        val c = async(start = UNDISPATCHED) { phone.await("other.c") {} }
        phone.releaseHost("host.")
        b.join()
        assertTrue(b.isCancelled)
        assertEquals(listOf("other.c"), phone.waiting())
        current.close()
        withTimeout(1_000) { c.await() }!!.close()
    }

    @Test fun aLateNotificationCannotTakeOverForANewRequestFromTheSameSession() = runTest {
        val phone = PhoneControl()
        val holder = phone.claim("a")!!
        val old = async(start = UNDISPATCHED) { phone.await("b") {} }
        val oldRequest = phone.takeoverId("b")!!
        old.cancel()
        old.join()
        val fresh = async(start = UNDISPATCHED) { phone.await("b") {} }
        val freshRequest = phone.takeoverId("b")!!
        assertFalse(phone.preempt("b", oldRequest))
        assertFalse(phone.preempt("c", freshRequest))
        assertEquals("a", phone.owner())
        assertFalse(fresh.isCompleted)
        assertTrue(phone.preempt("b", freshRequest))
        assertNull(phone.takeoverId("b"))
        assertFalse(phone.preempt("b", freshRequest))
        holder.close()
        withTimeout(1_000) { fresh.await() }!!.close()
        assertNull(phone.owner())
    }
}
