package com.meixu6693.dshdeck.core.harness

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneRequestSignatureTest {
    private val secret = "deck-token"
    private val body = """{"jsonrpc":"2.0","method":"tools/call"}""".toByteArray()

    @Test
    fun `signature round trips`() {
        val header = PhoneRequestSignature.sign(secret, body)
        assertEquals(true, PhoneRequestSignature.verify(secret, body, header))
    }

    @Test
    fun `tampered body fails`() {
        val header = PhoneRequestSignature.sign(secret, body)
        assertFalse(PhoneRequestSignature.verify(secret, body + " ".toByteArray(), header)!!)
    }

    @Test
    fun `wrong secret fails`() {
        val header = PhoneRequestSignature.sign("other", body)
        assertFalse(PhoneRequestSignature.verify(secret, body, header)!!)
    }

    @Test
    fun `missing header is reported as absent`() {
        assertNull(PhoneRequestSignature.verify(secret, body, null))
        assertTrue(PhoneRequestSignature.verify(secret, body, "") == null)
    }
}