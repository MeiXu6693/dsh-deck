package com.meixu6693.dshdeck.core.harness

import com.meixu6693.dshdeck.core.tool.ToolExecution
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneCallLedgerTest {
    private var now = 1_000L
    private val ledger = PhoneCallLedger(ttlMs = 60_000L) { now }

    private fun ok(): ToolExecution = ToolExecution(buildJsonObject {
        put("ok", true)
        put("marker", "tapped")
    })

    private fun failed(code: String): ToolExecution = ToolExecution(buildJsonObject {
        put("ok", false)
        put("error", code)
    })

    @Test
    fun `replays a completed call without executing again`() {
        ledger.remember("c-1", ok())
        assertEquals("tapped", ledger.replay("c-1")!!.content["marker"]?.toString()?.trim('"'))
    }

    @Test
    fun `expires entries after the ttl`() {
        ledger.remember("c-2", ok())
        now += 61_000L
        assertNull(ledger.replay("c-2"))
    }

    @Test
    fun `does not cache pre-execution failures so retry can proceed`() {
        ledger.remember("c-3", failed(PhoneErrorCodes.PERMISSION_DENIED))
        assertNull(ledger.replay("c-3"))
        assertEquals(0, ledger.size())
    }

    @Test
    fun `caches possibly-executed results so retry cannot repeat the action`() {
        ledger.remember("c-4", failed(PhoneErrorCodes.EXECUTION_UNCONFIRMED))
        assertTrue(ledger.replay("c-4") != null)
        assertFalse(PhoneErrorCodes.retryable(PhoneErrorCodes.EXECUTION_UNCONFIRMED))
    }

    @Test
    fun `classifies retryability`() {
        assertTrue(PhoneErrorCodes.retryable(PhoneErrorCodes.APP_UNREACHABLE))
        assertTrue(PhoneErrorCodes.retryable(PhoneErrorCodes.APP_NOT_READY))
        assertFalse(PhoneErrorCodes.retryable(PhoneErrorCodes.EXECUTION_UNCONFIRMED))
        assertFalse(PhoneErrorCodes.retryable(PhoneErrorCodes.PERMISSION_DENIED))
        assertTrue(PhoneErrorCodes.possiblyExecuted(PhoneErrorCodes.EXECUTION_UNCONFIRMED))
    }
}