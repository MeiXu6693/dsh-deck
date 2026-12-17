package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.core.harness.PhoneCallAdmission
import org.junit.Assert.*
import org.junit.Test

class AndroidUseConsentTest {
    private val consent = AndroidUseConsent

    @Test fun verifiedIdentitySeparatesUsersPackagesAndSigners() {
        val a = byteArrayOf(1)
        val b = byteArrayOf(2)
        val key = consent.identity("a.b", 0, listOf(a, b))
        assertTrue(key.persistable)
        assertTrue(key.id.matches(Regex("[0-9a-f]{64}")))
        assertEquals(key, consent.identity("a.b", 0, listOf(b, a)))
        assertNotEquals(key, consent.identity("a.b", 10, listOf(a, b)))
        assertNotEquals(key, consent.identity("a.c", 0, listOf(a, b)))
        assertFalse(consent.matches("phone_tap", key.id, consent.identity("a.b", 0, listOf(a))))
        assertFalse(consent.identity("a.b", 0, emptyList()).persistable)
        assertFalse(consent.matches("phone_system_command", key.id, key))
        assertFalse(consent.matches("phone_tap", null, key))
        assertTrue(consent.matches("phone_launch_app", key.id, key))
    }

    @Test fun onlyActiveInteractiveAndroidUseIsEligible() {
        var active = true
        fun allowed(task: String = "u.turn", signed: Boolean = true, android: Boolean = true,
                    web: Boolean = true, scheduled: Boolean = false) =
            consent.interactive(PhoneCallAdmission(task, { active }, androidUse = signed), android, web, scheduled)
        assertTrue(allowed())
        assertFalse(allowed("s.turn"))
        assertFalse(allowed(signed = false))
        assertFalse(allowed(android = false))
        assertFalse(allowed(web = false))
        assertFalse(allowed(scheduled = true))
        active = false
        assertFalse(allowed())
    }
}
