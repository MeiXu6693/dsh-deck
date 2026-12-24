package com.meixu6693.dshdeck.share

import java.io.IOException
import java.io.InputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ShareInboxTest {
    @get:Rule val root = TemporaryFolder()

    @Test fun cancelledReviewDoesNotBlockTheChosenSession() {
        val inbox = ShareInbox()
        val first = inbox.reserve(root.root)!!
        val next = inbox.reserve(root.root)!!
        first.copy("photo", "image/jpeg") { "image".byteInputStream() }
        first.complete("")
        next.complete("note")
        assertSame(first, inbox.review(first.token))
        assertFalse(first.confirmed)
        next.confirm("s2")
        inbox.discard(first)
        assertFalse(first.directory.exists())
        assertNull(inbox.review(next.token))
        assertSame(next, inbox.pending())
        assertEquals("s2", Json.parseToJsonElement(next.manifest!!).jsonObject.getValue("target").jsonPrimitive.content)
    }

    @Test fun concurrentSharesStayInOrderUntilTheirOwnAcknowledgement() {
        val inbox = ShareInbox()
        val first = inbox.reserve(root.root)!!
        val next = inbox.reserve(root.root)!!
        next.complete("next")
        assertNull(inbox.pending())
        assertFalse(inbox.finish(first.token))
        first.copy("../file", "text/plain") { "a file".byteInputStream() }
        first.complete("caption")
        assertSame(first, inbox.pending())
        assertFalse(inbox.finish(next.token))
        assertNull(first.read(next.token, 0, 0, 1))
        assertNull(first.read(first.token, 0, 0, Int.MAX_VALUE))
        assertNull(first.read(first.token, 0, -1, 1))
        assertNull(first.read(first.token, 0, Long.MAX_VALUE, 1))
        assertEquals("file", first.read(first.token, 0, 2, 10)!!.decodeToString())
        assertTrue(inbox.finish(first.token))
        assertFalse(first.directory.exists())
        assertTrue(root.root.listFiles()!!.isEmpty())
        assertFalse(inbox.finish(first.token))
        assertSame(next, inbox.pending())
    }

    @Test fun failedCopiesCleanPartialBytesAndKeepNamesReasonsAndText() {
        val batch = ShareInbox.Batch(root.root, 4)
        batch.copy("first", null) { "123".byteInputStream() }
        batch.copy("excess", null) { "45".byteInputStream() }
        batch.copy("broken", null) {
            object : InputStream() {
                var sent = false
                override fun read(): Int {
                    if (sent) throw IOException("private")
                    sent = true
                    return 0
                }
            }
        }
        batch.copy("last", null) { "4".byteInputStream() }
        batch.complete("notes")
        val manifest = Json.parseToJsonElement(batch.manifest!!).jsonObject
        assertEquals("notes", manifest.getValue("text").jsonPrimitive.content)
        assertEquals(listOf("first", "last"), manifest.getValue("files").jsonArray.map {
            it.jsonObject.getValue("name").jsonPrimitive.content
        })
        assertEquals(listOf("too_large", "unreadable"), manifest.getValue("failures").jsonArray.map {
            it.jsonObject.getValue("reason").jsonPrimitive.content
        })
        assertEquals(listOf("123", "4"), batch.directory.listFiles()!!.map { it.readText() }.sorted())
        assertFalse(batch.manifest!!.contains("private"))
    }

    @Test fun aDeniedBatchStillReachesTheReviewScreen() {
        val inbox = ShareInbox()
        val batch = inbox.reserve(root.root)!!
        batch.reject("file", "no_permission")
        batch.complete("still useful")
        val manifest = Json.parseToJsonElement(inbox.pending()!!.manifest!!).jsonObject
        assertEquals("still useful", manifest.getValue("text").jsonPrimitive.content)
        assertTrue(manifest.getValue("files").jsonArray.isEmpty())
        assertEquals("no_permission", manifest.getValue("failures").jsonArray.single().jsonObject.getValue("reason").jsonPrimitive.content)
    }
}
