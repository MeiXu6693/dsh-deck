package com.meixu6693.dshdeck.core.cap.phone.grant

import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineStart.UNDISPATCHED
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 手机控制权状态机：租约 / runGate / handoff 三个维度与派生值。 */
class PhoneControlTest {
    private val a = "host.a"
    private val b = "host.b"
    private val key = "42"

    private fun PhoneControl.openWaiting() = openHandoff(key, "a", "call-1")

    @Test
    fun claimIsExclusive() {
        val control = PhoneControl()
        val held = control.claim(a)
        assertNotNull(held)
        assertNull(control.claim(b))
        held!!.close()
        assertNotNull(control.claim(b))
    }

    @Test
    fun nonAutomaticRunGateBlocksClaim() {
        val control = PhoneControl()
        // 只挡别人：b 手动控制时 a 排队，b 自己照样能拿
        control.setRunGate(b, PhoneControl.RunGate.Manual)
        assertNull(control.claim(a))
        control.claim(b)!!.close()
        control.setRunGate(b, PhoneControl.RunGate.Automatic)
        assertNotNull(control.claim(a))
    }

    @Test
    fun turnKeepsLeaseWithoutActiveCall() {
        val control = PhoneControl()
        assertTrue(control.turn(a, "t1", acquire = true))
        assertNull(control.claim(b))
        assertTrue(control.turn(a, "t1", acquire = false))
        assertNotNull(control.claim(b))
    }

    @Test
    fun handoffPausesLeaseForEveryone() {
        val control = PhoneControl()
        val held = control.claim(a)!!
        control.openWaiting()
        control.confirmHandoff(key)
        assertTrue(control.snapshot().paused)
        assertNull(control.claim(b))
        // 自己也要拿不到：身份保留但不给执行权
        held.close()
        assertNull(control.claim(a))
        control.clearHandoff()
        assertFalse(control.snapshot().paused)
        assertNotNull(control.claim(a))
    }

    @Test
    fun failHandoffKeepsHandedOverAndAllowsRetry() {
        val control = PhoneControl()
        control.openWaiting()
        control.confirmHandoff(key)
        control.failHandoff(key, PhoneControl.HandoffProblem.MoveBackFailed)
        val snap = control.snapshot()
        assertEquals(PhoneControl.HandoffPhase.HandedOver, snap.handoff?.phase)
        assertEquals(PhoneControl.HandoffProblem.MoveBackFailed, snap.handoff?.problem)
        // 重试＝再确认一次交还，状态照样清空
        control.clearHandoff()
        assertNull(control.snapshot().handoff)
    }

    @Test
    fun confirmIgnoresStaleKey() {
        val control = PhoneControl()
        control.openWaiting()
        control.confirmHandoff("other")
        assertEquals(PhoneControl.HandoffPhase.Waiting, control.snapshot().handoff?.phase)
    }

    @Test
    fun clearHandoffForOnlyItsSession() {
        val control = PhoneControl()
        control.openWaiting()
        control.clearHandoffFor("b")
        assertNotNull(control.snapshot().handoff)
        control.clearHandoffFor("a")
        assertNull(control.snapshot().handoff)
    }

    @Test
    fun preemptSwapsOwnerAndWakesWaiter() = runTest {
        val control = PhoneControl()
        control.claim(a)!!
        var prompted = false
        val waiter = async(start = UNDISPATCHED) { control.await(b) { prompted = true } }
        assertTrue(prompted)
        assertTrue(control.preempt(b, control.takeoverId(b)!!))
        assertNotNull(withTimeout(1_000) { waiter.await() })
        assertEquals(b, control.owner())
    }

    @Test
    fun settleReleasesAndWakesQueue() = runTest {
        val control = PhoneControl()
        control.claim(a)!!
        val waiter = async(start = UNDISPATCHED) { control.await(b) {} }
        assertTrue(control.settle(a))
        assertNotNull(withTimeout(1_000) { waiter.await() })
    }

    @Test
    fun snapshotIsConsistentAndDerived() {
        val control = PhoneControl()
        val seen = mutableListOf<PhoneControl.Snapshot>()
        control.onChange { seen.add(it) }
        control.claim(a)!!.close()
        control.openWaiting()
        control.confirmHandoff(key)
        assertTrue(seen.last().paused)
        assertFalse(seen.last().automatic)
        control.clearHandoff()
        assertTrue(seen.last().automatic)
    }

    @Test
    fun automaticRequiresAutomaticGate() {
        val control = PhoneControl()
        control.setRunGate(a, PhoneControl.RunGate.Requesting)
        assertNotNull(control.claim(a))            // 自己的闸门不挡自己
        assertFalse(control.snapshot().automatic)  // 但快照如实报告
        assertNull(control.claim(b))               // 挡住别人
        control.setRunGate(a, PhoneControl.RunGate.Automatic)
        assertTrue(control.snapshot().automatic)
    }

    @Test
    fun ownsRequiresExactWireTokenAndGeneration() {
        val control = PhoneControl()
        assertTrue(control.turn(a, "t1", 5L, acquire = true))
        assertTrue(control.owns(a, "t1", 5L))
        assertFalse(control.owns(a, "t1", 6L))
        assertFalse(control.owns(a, "t2", 5L))
        assertFalse(control.owns(b, "t1", 5L))
        control.openWaiting()
        control.confirmHandoff(key)
        assertFalse(control.owns(a, "t1", 5L))
        control.clearHandoff()
        assertTrue(control.owns(a, "t1", 5L))
        assertTrue(control.turn(a, "t1", 5L, acquire = false))
        assertFalse(control.owns(a, "t1", 5L))
    }

    @Test
    fun reservedTurnSurvivesUntilFirstWebTaskAndRejectsStaleRelease() {
        val control = PhoneControl(alive = { false })
        assertTrue(control.turn(a, "first", 1L, true))
        assertTrue(control.turn(a, "first", 1L, true))
        assertFalse(control.turn(a, "replacement", 1L, true))
        assertFalse(control.turn(b, "second", 1L, true))
        assertNull(control.claim(b))
        assertFalse(control.turn(a, "wrong", 1L, false))
        assertTrue(control.owns(a, "first", 1L))
        assertTrue(control.turn(a, "first", 1L, false))
        assertTrue(control.turn(b, "second", 1L, true))
        control.releaseHost("host.")
        assertTrue(control.turn(a, "third", 1L, true))
    }
}
