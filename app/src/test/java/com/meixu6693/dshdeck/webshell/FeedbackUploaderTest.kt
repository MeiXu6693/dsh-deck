package com.meixu6693.dshdeck.webshell

import java.util.UUID
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FeedbackUploaderTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun retryKeepsTheDraftAndOnlyAServerReceiptCounts() = runBlocking {
        MockWebServer().use { server ->
            val path = "/v1/reports"
            val id = "DECK-1234567890ABCDEF1234"
            val body = """{"ok":true,"id":"$id"}"""
            val archive = temp.newFile().apply { writeBytes(ByteArray(128) { it.toByte() }) }
            val key = UUID.randomUUID()
            val upload = FeedbackUploader(server.url(path).toString(), OkHttpClient())
            for ((code, text) in listOf(503 to body, 201 to "{}", 413 to "", 429 to "", 201 to body)) {
                server.enqueue(MockResponse().setResponseCode(code).setBody(text))
                val result = runCatching { upload.send(archive, key) }
                if (code == 201 && text == body) assertEquals(id, result.getOrThrow())
                else assertTrue(result.exceptionOrNull() is FeedbackError)
                val request = server.takeRequest()
                assertEquals(path, request.path)
                assertEquals("POST", request.method)
                assertEquals("application/zip", request.getHeader("Content-Type"))
                assertEquals(archive.length().toString(), request.getHeader("Content-Length"))
                assertEquals(key.toString(), request.getHeader("Idempotency-Key"))
                assertArrayEquals(archive.readBytes(), request.body.readByteArray())
            }
        }
    }
}
