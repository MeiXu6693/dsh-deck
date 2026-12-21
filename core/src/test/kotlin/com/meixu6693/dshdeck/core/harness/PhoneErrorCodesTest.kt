package com.meixu6693.dshdeck.core.harness

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class PhoneErrorCodesTest {
    @Test
    fun `a pending approval is never cached and never auto retried`() {
        assertEquals(false, PhoneErrorCodes.retryable(PhoneErrorCodes.PERMISSION_REQUIRED))
        assertEquals(true, PhoneErrorCodes.beforeExecution(PhoneErrorCodes.PERMISSION_REQUIRED))
        assertEquals(false, PhoneErrorCodes.possiblyExecuted(PhoneErrorCodes.PERMISSION_REQUIRED))
    }

    @Test
    fun `legacy expiry codes stay distinct from window changes`() {
        assertEquals("phone_ref_expired", PhoneErrorCodes.normalize("ref_expired"))
        assertEquals("phone_ref_expired", PhoneErrorCodes.normalize("snapshot_expired"))
        assertEquals("phone_ref_expired", PhoneErrorCodes.normalize("STALE_SNAPSHOT"))
    }

    @Test
    fun `concurrent request codes map to in-flight and in-use`() {
        assertEquals(PhoneErrorCodes.IN_FLIGHT, PhoneErrorCodes.normalize("duplicate_phone_request"))
        assertEquals(PhoneErrorCodes.IN_USE, PhoneErrorCodes.normalize("phone_waiting_for_user"))
    }

    @Test
    fun `unknown codes pass through unchanged`() {
        assertEquals("phone_permission_denied", PhoneErrorCodes.normalize("phone_permission_denied"))
        assertEquals(null, PhoneErrorCodes.normalize(null))
    }

    @Test
    fun `content normalization rewrites the error and adds retryable`() {
        val raw = buildJsonObject { put("ok", false); put("error", "ref_expired") }
        val normalized = PhoneErrorCodes.normalizeContent(raw)
        assertEquals("\"phone_ref_expired\"", normalized["error"].toString())
        assertEquals("false", normalized["retryable"].toString())
    }

    @Test
    fun `success content is untouched`() {
        val ok = buildJsonObject { put("ok", true) }
        assertSame(ok, PhoneErrorCodes.normalizeContent(ok))
    }
}