package com.meixu6693.dshdeck.core.harness

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidUseMetadataTest {
    private val meta = AndroidUseMetadata(
        packageName = "com.example.probe", user = 0, displayId = 3, generation = 7,
        windowId = "display:3:user:0:window:42", displayWidth = 1080, displayHeight = 2400,
        bounds = AndroidUseBounds(0, 0, 1080, 2400), displayInstance = "display:3:gen:7",
    )

    @Test
    fun roundTripPreservesTrustedWindowFields() {
        val parsed = AndroidUseMetadata.parseRequest(meta.toJson())
        assertEquals(meta, parsed)
        assertTrue(meta.sameTarget(parsed!!, requireWindow = true))
        assertTrue(meta.sameReadTarget(parsed))
    }

    @Test
    fun rejectsMalformedOrMainDisplayRequests() {
        assertNull(AndroidUseMetadata.parseRequest(null))
        assertNull(AndroidUseMetadata.parseRequest(buildJsonObject { put("displayId", 3) }))
        val main = JsonObject(meta.toJson() + ("displayId" to kotlinx.serialization.json.JsonPrimitive(0)))
        assertNull(AndroidUseMetadata.parseRequest(main))
        val outside = JsonObject(meta.toJson() + ("bounds" to buildJsonObject {
            put("x", 0); put("y", 0); put("width", 1081); put("height", 2400)
        }))
        assertNull(AndroidUseMetadata.parseRequest(outside))
    }

    @Test
    fun staleTargetOrGeometryNeverMatchesInput() {
        val stale = meta.copy(generation = 6)
        assertFalse(meta.sameTarget(stale, requireWindow = true))
        val moved = meta.copy(bounds = AndroidUseBounds(0, 0, 1080, 2300))
        assertFalse(meta.sameTarget(moved, requireWindow = true))
        val otherDisplay = meta.copy(displayId = 4)
        assertFalse(meta.sameTarget(otherDisplay, requireWindow = true))
        val newer = meta.copy(generation = 8)
        assertTrue(newer.sameReadTarget(meta))
        assertFalse(newer.sameTarget(meta, requireWindow = true))
    }
}
