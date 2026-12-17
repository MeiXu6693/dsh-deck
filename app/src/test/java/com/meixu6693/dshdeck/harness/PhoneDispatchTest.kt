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
        val permit = PhoneDispatch(PhoneApp("com.example.app", 0), false, { true }, { true }, { true })
        permit.ownsCheck = { false }
        val refusal = assertThrows(PhoneDispatch.Refused::class.java) { permit.mark() }
        assertEquals("phone_permission_changed", refusal.code)
        assertFalse(permit.sent)
    }
}
