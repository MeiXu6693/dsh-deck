package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.core.harness.LocalPhoneMcp
import com.meixu6693.dshdeck.core.model.ToolSpec
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 首个 tools/call 的「就地绑定」契约：带 X-Deck-Session 的调用必须先去建这个会话的
 * Android turn；建不出来立即回明确错误，不能把宿主拖到传输层超时。
 */
class LocalPhoneMcpBindingTest {

    @Test
    fun firstCallBindsAndFailsFastWhenTheTurnCannotBeProduced() {
        val attempts = AtomicInteger()
        val endpoint = LocalPhoneMcp(
            unboundTools = listOf(ToolSpec("phone_launch_app", "Launch an app", "{\"type\":\"object\"}")),
            awaitBinding = {
                attempts.incrementAndGet()
                null
            },
            resolve = { null },
        )
        try {
            val reply = call(endpoint.url, endpoint.authorization)
            assertTrue("expected a structured phone error, got: $reply", reply.contains("phone_setup_required"))
            assertTrue("expected a fixed agent message, got: $reply", reply.contains("agentMessage"))
            assertEquals("binding must be attempted exactly once", 1, attempts.get())
        } finally {
            endpoint.close()
        }
    }

    private fun call(url: String, authorization: String, extra: String = ""): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Authorization", authorization)
            connection.setRequestProperty("X-Deck-Session", "s1")
            connection.setRequestProperty("Content-Type", "application/json")
            val body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\"," +
                "\"params\":{$extra\"name\":\"phone_launch_app\",\"arguments\":{\"package\":\"com.example.app\"}}}"
            connection.outputStream.use { it.write(body.toByteArray()) }
            val stream = if (connection.responseCode == 200) connection.inputStream else connection.errorStream
            stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        } finally {
            connection.disconnect()
        }
    }
    @Test
    fun closingAnEndpointInvalidatesItsAuthorizationAndANewEndpointRejectsIt() {
        val first = LocalPhoneMcp(
            unboundTools = emptyList(),
            awaitBinding = { null },
            resolve = { null },
        )
        val oldUrl = first.url
        val oldAuthorization = first.authorization
        first.close()
        val afterClose = runCatching { status(oldUrl, oldAuthorization) }
        assertTrue("closed endpoint must not accept old credentials", afterClose.isFailure)

        val second = LocalPhoneMcp(
            unboundTools = emptyList(),
            awaitBinding = { null },
            resolve = { null },
        )
        try {
            assertEquals(401, status(second.url, oldAuthorization))
            assertEquals(401, status(second.url, "Bearer wrong"))
            assertEquals(200, status(second.url, second.authorization))
        } finally {
            second.close()
        }
    }

    private fun status(url: String, authorization: String): Int {
        val connection = URL(url).openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.connectTimeout = 2_000
            connection.readTimeout = 2_000
            connection.setRequestProperty("Authorization", authorization)
            connection.setRequestProperty("Content-Type", "application/json")
            val body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{}}"
            connection.outputStream.use { it.write(body.toByteArray()) }
            if (connection.responseCode == 200) connection.inputStream.close() else connection.errorStream?.close()
            connection.responseCode
        } finally {
            connection.disconnect()
        }
    }

    @Test fun malformedMetadataCannotEnterTheUnsignedToolPath() {
        val attempts = AtomicInteger()
        val endpoint = LocalPhoneMcp(
            unboundTools = listOf(ToolSpec("phone_launch_app", "Launch an app", "{\"type\":\"object\"}")),
            awaitBinding = { attempts.incrementAndGet(); null },
            resolve = { null },
        )
        try {
            for (value in listOf("null", "true", "[]", "123")) {
                val reply = call(endpoint.url, endpoint.authorization, "\"_meta\":$value,")
                assertTrue(reply, reply.contains("invalid_arguments"))
            }
            assertEquals(0, attempts.get())
        } finally {
            endpoint.close()
        }
    }
}
