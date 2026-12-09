package com.meixu6693.dshdeck.core.cap.phone.grant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 单一控制状态机：租约、手动相、接管相在同一个 snapshot 里。 */
class PhoneControlTest {
    private val a = "host.session-a"
    private val b = "host.session-b"

    @Test
    fun claimGivesExclusiveOwnership() {
        val control = PhoneControl()
        val held = control.claim(a)
        assertNotNull(held)
        assertNull(control.claim(b))
        held!!.close()
        assertNull(control.owner())
    }

    @Test
    fun sameOwnerCanNestClaims() {
        val control = PhoneControl()
        val first = control.claim(a)!!
        val second = control.claim(a)!!
        first.close()
        assertEquals(a, control.owner())
        second.close()
        assertNull(control.owner())
    }

    @Test
    fun blockedOwnerCannotClaim() {
        val control = PhoneControl(blocked = { it == a })
        assertNull(control.claim(a))
        assertNull(control.owner())
    }

    @Test
    fun preemptMovesOwnershipAndClearsWaiting() {
        val control = PhoneControl()
        control.claim(a)
        assertTrue(control.preempt(b))
        assertEquals(b, control.owner())
        assertTrue(control.waiting().isEmpty())
    }

    @Test
    fun settleReleasesEvenWithDepth() {
        val control = PhoneControl()
        control.turn(a, "t1", true)
        assertTrue(control.settle(a))
        assertNull(control.owner())
    }

    @Test
    fun manualPhaseMakesSnapshotNonAutomatic() {
        val control = PhoneControl()
        assertTrue(control.snapshot().automatic)
        control.setManual(a, PhoneControl.Manual.Manual)
        assertFalse(control.snapshot().automatic)
        control.setManual(a, PhoneControl.Manual.Automatic)
        assertTrue(control.snapshot().automatic)
    }

    @Test
    fun handedOverAlsoBlocksAutomatic() {
        val control = PhoneControl()
        control.setTakeover(a, PhoneControl.Takeover.HandedOver, "42")
        val snap = control.snapshot()
        assertEquals(PhoneControl.Takeover.HandedOver, snap.takeover)
        assertEquals("42", snap.takeoverInfo?.key)
        assertFalse(snap.automatic)
    }

    @Test
    fun listenerSeesEveryChange() {
        val control = PhoneControl()
        val seen = mutableListOf<PhoneControl.Snapshot>()
        control.onChange { seen.add(it) }
        control.claim(a)?.close()
        control.setManual(a, PhoneControl.Manual.Manual)
        assertTrue(seen.size >= 3)
        assertEquals(PhoneControl.Manual.Manual, seen.last().manual)
    }
}