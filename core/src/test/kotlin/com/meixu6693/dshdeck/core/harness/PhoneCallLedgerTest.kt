package com.meixu6693.dshdeck.core.harness

import com.meixu6693.dshdeck.core.agent.ExternalTurn
import com.meixu6693.dshdeck.core.model.ToolSpec
import com.meixu6693.dshdeck.core.safety.gate.ConfirmationRequest
import com.meixu6693.dshdeck.core.tool.ToolExecution
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Exercise the real HTTP boundary. Only the action on the phone is a stand-in. */
class PhoneCallLedgerTest {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val sequence = AtomicInteger()
    private val calls = AtomicInteger()
    private var execute: suspend () -> String? = { null }
    private val turn = object : ExternalTurn {
        override val prompt = ""
        override val tools = listOf("phone_launch_app", "phone_list_apps", "phone_tap", "hand_to_user", "phone_system_command")
            .map { ToolSpec(it, it, "{}") }
        override fun preview(text: String) = Unit
        override suspend fun approve(request: ConfirmationRequest) = false
        override suspend fun call(name: String, arguments: JsonObject): ToolExecution {
            val number = calls.incrementAndGet()
            val error = execute()
            return ToolExecution(buildJsonObject {
                put("ok", error == null)
                put("sequence", number)
                if (error != null) put("error", error)
            })
        }
    }
    private val endpoint = LocalPhoneMcp(
        unboundTools = turn.tools,
        phoneGeneration = { 1L },
        updatePhoneTurnGeneration = { _, _, _, _ -> true },
        ownsPhone = { _, _, _ -> true },
        resolve = { LocalPhoneMcp.Binding(turn, scope) },
    )

    @After fun close() {
        endpoint.close()
        scope.cancel()
    }

    private fun request(method: String, params: String, user: Boolean = false, signed: Boolean = true): String {
        val id = sequence.incrementAndGet()
        val body = """{"jsonrpc":"2.0","id":"$id","method":"$method","params":$params}""".toByteArray()
        val http = URL(endpoint.url).openConnection() as HttpURLConnection
        try {
            http.doOutput = true
            http.connectTimeout = 3_000
            http.readTimeout = 5_000
            http.setRequestProperty("Authorization", endpoint.authorization)
            http.setRequestProperty("X-Deck-Session", "host.session")
            http.setRequestProperty("X-Deck-Tool-Scope", if (user) "user" else "automatic")
            if (signed) http.setRequestProperty(PhoneRequestSignature.HEADER, PhoneRequestSignature.sign(endpoint.authorization, body))
            http.outputStream.use { it.write(body) }
            if (http.responseCode != 200) return "HTTP " + http.responseCode
            return http.inputStream.bufferedReader().use { it.readText() }
        } finally {
            http.disconnect()
        }
    }

    private fun claim(token: String = "a") = request("deck/claimTurn", """{"token":"$token"}""")
    private fun call(name: String = "phone_launch_app", id: String = "same", user: Boolean = false,
                     turnToken: String? = null, selected: Boolean = name in setOf("phone_launch_app", "phone_tap")): String {
        val params = buildJsonObject {
            put("name", name)
            put("arguments", buildJsonObject {})
            put("_meta", buildJsonObject {
                put("callId", id)
                if (selected) put("cuaApplicationId", "b".repeat(64))
                turnToken?.let { put("turnToken", it) }
            })
        }
        return request("tools/call", params.toString(), user)
    }

    @Test fun aDelayedSignedCallCannotBorrowTheNextTurnInTheSameSession() {
        claim("a")
        request("deck/releaseTurn", """{"token":"a"}""")
        claim("b")
        assertTrue(call(turnToken = "a").contains(PhoneErrorCodes.PERMISSION_CHANGED))
        assertTrue(call(turnToken = "b").contains("sequence"))
        assertEquals(1, calls.get())
    }

    @Test fun webAppOperationsRequireSelectionBeforeBinding() {
        claim()
        assertFalse(call(selected = false).contains("sequence"))
        assertTrue(call(selected = true).contains("sequence"))
        assertEquals(1, calls.get())
    }

    @Test fun repeatedAndConcurrentActionsNeverReachThePhoneTwice() = runBlocking {
        claim()
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        execute = { started.countDown(); finish.await(4, TimeUnit.SECONDS); null }
        val initial = async(Dispatchers.IO) { call() }
        try {
            assertTrue(started.await(3, TimeUnit.SECONDS))
            assertTrue(call().contains(PhoneErrorCodes.EXECUTION_UNCONFIRMED))
        } finally {
            finish.countDown()
        }
        assertTrue(initial.await().contains("sequence"))
        claim()
        assertTrue(call().contains(PhoneErrorCodes.EXECUTION_UNCONFIRMED))
        assertEquals(1, calls.get())
    }

    @Test fun observationsAreFreshAndCallIdsBelongToOneTurn() {
        claim()
        repeat(2) { assertTrue(call("phone_list_apps").contains("sequence")) }
        assertTrue(call().contains("sequence"))
        request("deck/releaseTurn", """{"token":"a"}""")
        assertTrue(call().contains(PhoneErrorCodes.PERMISSION_CHANGED))
        claim("b")
        assertTrue(call().contains("sequence"))
        assertEquals(4, calls.get())
    }

    @Test fun pendingApprovalCanResumeButUnknownDeliveryCannotRepeat() {
        claim()
        execute = { PhoneErrorCodes.PERMISSION_REQUIRED }
        assertTrue(call().contains(PhoneErrorCodes.PERMISSION_REQUIRED))
        execute = { PhoneErrorCodes.EXECUTION_UNCONFIRMED }
        repeat(2) { assertTrue(call().contains(PhoneErrorCodes.EXECUTION_UNCONFIRMED)) }
        assertEquals(2, calls.get())
    }

    @Test fun signedHandoffUsesTheUserScopeWithoutWindowMetadata() {
        claim()
        assertFalse(call("hand_to_user").contains("sequence"))
        assertFalse(call("phone_tap").contains("sequence"))
        assertTrue(call("hand_to_user", user = true).contains("sequence"))
        assertEquals(1, calls.get())
    }

    @Test fun webCannotFallBackToRawTools() {
        assertEquals("HTTP 401", request("deck/claimTurn", """{"token":"a"}""", signed = false))
        claim()
        assertFalse(request("tools/list", "{}").contains("phone_system_command"))
        assertFalse(request("tools/call", """{"name":"phone_launch_app"}""").contains("sequence"))
        assertFalse(call(id = "bad id").contains("sequence"))
        assertFalse(call("phone_system_command").contains("sequence"))
        assertEquals(0, calls.get())
    }
}
