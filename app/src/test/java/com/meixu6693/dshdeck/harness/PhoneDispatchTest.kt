package com.meixu6693.dshdeck.harness

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneDispatchTest {
    @Test
    fun revokedBeforeDispatchDoesNotJournalAnAction() {
        var journaled = false
        val permit = PhoneDispatch(PhoneApp("com.example.app", 0), false, { false }, { true }) {
            journaled = true
            true
        }

        val refusal = assertThrows(PhoneDispatch.Refused::class.java) { permit.mark() }
        assertEquals("phone_permission_changed", refusal.code)
        assertFalse(permit.sent)
        assertFalse(journaled)
    }

    @Test
    fun revocationDuringJournalWriteDoesNotAuthorizeDispatch() {
        var permitted = true
        val permit = PhoneDispatch(PhoneApp("com.example.app", 0), false, { permitted }, { true }) {
            permitted = false
            true
        }

        assertThrows(PhoneDispatch.Refused::class.java) { permit.mark() }
        assertFalse(permit.sent)
    }

    @Test
    fun losingTheConnectionAfterDispatchPreservesTheUncertainResult() {
        var connected = true
        val permit = PhoneDispatch(null, true, { true }, { connected }) { true }
        permit.mark()
        connected = false

        val refusal = assertThrows(PhoneDispatch.Refused::class.java) { permit.mark() }
        assertEquals("phone_connection_lost", refusal.code)
        assertTrue(permit.sent)
    }

    @Test
    fun appAndAndroidUserMustMatchTheApprovedTarget() {
        val permit = PhoneDispatch(PhoneApp("com.example.app", 10), false, { true }, { true }) { true }
        permit.checkTarget("com.example.app", 10, requireForeground = true)
        val refusal = assertThrows(PhoneDispatch.Refused::class.java) {
            permit.checkTarget("com.example.app", 0, requireForeground = true)
        }
        assertEquals("phone_target_changed", refusal.code)
        assertFalse(permit.sent)
    }

    @Test
    fun losingOwnershipBeforeDispatchRefusesWithoutSending() {
        var owns = true
        val permit = PhoneDispatch(PhoneApp("com.example.app", 0), false, { owns }, { true }) { true }
        permit.check()
        owns = false
        val refusal = assertThrows(PhoneDispatch.Refused::class.java) { permit.mark() }
        assertEquals("phone_permission_changed", refusal.code)
        assertFalse(permit.sent)
    }

    @Test fun pointsMustStayInsideTheObservedDialogBeforeDispatch() {
        val admission = com.meixu6693.dshdeck.core.harness.PhoneCallAdmission("t", { true }, androidUse = true)
        val window = com.meixu6693.dshdeck.core.harness.AndroidUseMetadata(
            "com.example.app", 0, 3, 1, "display:3:user:0:window:2", 500, 600,
            com.meixu6693.dshdeck.core.harness.AndroidUseBounds(50, 70, 100, 150), "display:3:gen:1",
        )
        val target = com.meixu6693.dshdeck.core.harness.PhoneReadTarget(admission, window)
        val permit = PhoneDispatch(PhoneApp(window.packageName, 0), false, { true }, { true }, target) { true }
        permit.checkPoint(50, 70)
        permit.checkPoint(149, 219)
        for ((x, y) in listOf(49 to 70, 50 to 69, 150 to 90, 125 to 220)) {
            assertThrows(PhoneDispatch.Refused::class.java) { permit.checkPoint(x, y) }
        }
        assertFalse(permit.sent)
    }
}
