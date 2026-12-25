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
    fun mainWindowCannotReuseSecondaryScreenOrPreviousInstance() {
        val main = meta.copy(displayId = 0, windowId = "display:0:user:0:window:42", displayInstance = "main:0:gen:7")
        assertEquals(main, AndroidUseMetadata.parseRequest(main.toJson()))
        assertFalse(main.sameReadTarget(meta))
        assertFalse(main.sameReadTarget(main.copy(displayInstance = "main:0:gen:6")))
    }

    @Test
    fun rejectsMalformedOrUnmarkedMainDisplayRequests() {
        assertNull(AndroidUseMetadata.parseRequest(null))
        assertNull(AndroidUseMetadata.parseRequest(JsonObject(meta.toJson() - "displayInstance")))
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

    @Test
    fun observationReadsCanAdvanceToNextWindowWithoutLooseningInput() {
        val next = meta.copy(
            generation = 8,
            windowId = "display:3:user:0:window:43",
            bounds = AndroidUseBounds(100, 200, 600, 800),
        )
        assertEquals(null, AndroidUseWindowGate.expectedError(
            "phone_list_elements", meta.packageName, meta.user, meta, next,
        ))
        assertEquals(null, AndroidUseWindowGate.expectedError(
            "phone_observe", meta.packageName, meta.user, meta, next,
        ))
        assertEquals(null, AndroidUseWindowGate.expectedError(
            "phone_screenshot", meta.packageName, meta.user, meta, next,
        ))
        assertEquals("phone_screen_changed", AndroidUseWindowGate.expectedError(
            "phone_tap", meta.packageName, meta.user, meta, next,
        ))

        val admission = PhoneCallAdmission(
            "u.turn", { true }, expectedAndroidUse = meta,
            androidUse = true, cuaApplicationId = "a".repeat(64),
        )
        val target = PhoneReadTarget(admission, next)
        assertEquals(next, AndroidUseWindowGate.readTarget(admission, target))
        assertEquals(meta, AndroidUseWindowGate.readTarget(admission, null))
        val otherAdmission = PhoneCallAdmission(
            "other", { true }, expectedAndroidUse = meta, androidUse = true,
        )
        assertEquals(meta, AndroidUseWindowGate.readTarget(admission, PhoneReadTarget(otherAdmission, next)))
        assertEquals(null, AndroidUseWindowGate.observationCompletionError(next, next))
        assertEquals(
            "phone_screen_changed",
            AndroidUseWindowGate.observationCompletionError(next, next.copy(windowId = "display:3:user:0:window:44")),
        )
        assertEquals(
            "phone_screen_changed",
            AndroidUseWindowGate.observationCompletionError(next, next.copy(bounds = AndroidUseBounds(0, 0, 10, 10))),
        )
    }

    @Test
    fun gateRejectsWrongIdentityAndGenerationRegression() {
        val newer = meta.copy(generation = 11, windowId = "display:3:user:0:window:99")
        assertEquals("phone_target_changed", AndroidUseWindowGate.expectedError(
            "phone_list_elements", "com.other", 0, meta, newer,
        ))
        assertEquals("phone_target_changed", AndroidUseWindowGate.expectedError(
            "phone_list_elements", meta.packageName, 10, meta, newer.copy(user = 10),
        ))
        assertEquals("phone_target_changed", AndroidUseWindowGate.expectedError(
            "phone_list_elements", meta.packageName, 0, meta, newer.copy(displayId = 4),
        ))
        assertEquals("phone_target_changed", AndroidUseWindowGate.expectedError(
            "phone_list_elements", meta.packageName, 0, meta, newer.copy(displayInstance = "display:3:gen:9"),
        ))
        assertEquals("phone_screen_changed", AndroidUseWindowGate.expectedError(
            "phone_list_elements", meta.packageName, 0, meta, meta.copy(generation = 6),
        ))
    }

    @Test
    fun metadataRejectsNumericStringsAndMalformedInstance() {
        for (field in listOf("displayWidth", "displayHeight", "user", "displayId", "generation")) {
            val wrong = JsonObject(meta.toJson() + (field to kotlinx.serialization.json.JsonPrimitive("12")))
            assertNull(field, AndroidUseMetadata.parseRequest(wrong))
        }
        assertNull(AndroidUseMetadata.parseRequest(JsonObject(meta.toJson() +
            ("displayInstance" to kotlinx.serialization.json.JsonPrimitive(false)))))
        val invalidBounds = JsonObject(meta.bounds.toJson() + ("x" to kotlinx.serialization.json.JsonPrimitive("0")))
        assertNull(AndroidUseMetadata.parseRequest(JsonObject(meta.toJson() + ("bounds" to invalidBounds))))
    }
}
