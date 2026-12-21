package com.meixu6693.dshdeck.core.screen.uistate

import com.meixu6693.dshdeck.core.harness.AndroidUseBounds
import com.meixu6693.dshdeck.core.harness.AndroidUseMetadata
import com.meixu6693.dshdeck.core.harness.PhoneCallAdmission
import com.meixu6693.dshdeck.core.screen.visual.Shots
import com.meixu6693.dshdeck.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AndroidUseCaptureTest {
    private val expected = AndroidUseMetadata("com.x", 0, 3, 1L, "w", 1080, 2400, AndroidUseBounds(0, 0, 1080, 2400), "display:3:gen:1")
    private fun admission(captureOnly: Boolean = true, valid: () -> Boolean = { true }) =
        PhoneCallAdmission("test", valid, expected, captureWindow = true, captureOnly = captureOnly)
    private fun session(port: ScreenPort) = ScreenSession(
        Surface(ScreenFamily("phone", "p"), port, { it }, ""), true, false, false, { null }, Shots(),
    )

    @Test fun screenshotKeepsLastRegisteredTreeAndOrdinaryObserveStillAdvances() = runTest {
        val screen = FakeScreen()
        val session = session(screen)
        val tree = withContext(admission(false)) { session.observe(false) }
        assertEquals(JsonPrimitive(true), tree.content["elements"]!!.jsonArray.first().jsonObject["clickable"])
        val last = session.lastSnapshot
        val capture = withContext(admission()) { session.observe(false) }
        assertEquals(JsonPrimitive(true), capture.content["snapshotPreserved"])
        assertArrayEquals(screen.png, capture.images.single())
        assertFalse(capture.content.containsKey("snapshotId"))
        assertFalse(capture.content.containsKey("elements"))
        assertSame(last, session.lastSnapshot)
        assertEquals(1, screen.snapshots)
        val next = withContext(admission(false)) { session.observe(false) }
        assertNotEquals(tree.content["snapshotId"], next.content["snapshotId"])
        assertEquals(2, screen.snapshots)
    }

    @Test fun neverReturnsPixelsOnProtectionTargetChangeOrRevocation() = runTest {
        for (reason in listOf("protected", "app", "revoked", "missing")) {
            val fake = FakeScreen()
            var active = true
            val port = object : ScreenPort by fake {
                override suspend fun peek() = fake.peek().copy(
                    packageName = if (reason == "app") "other.app" else "com.x",
                    protected = reason == "protected",
                )
                override suspend fun screenshotPng(): ByteArray? {
                    if (reason == "revoked") active = false
                    return fake.png.takeUnless { reason == "missing" }
                }
            }
            val result = withContext(admission { active }) { session(port).observe(false) }
            assertEquals(reason, JsonPrimitive(false), result.content["ok"])
            assertTrue(reason, result.images.isEmpty())
            assertEquals(0, fake.snapshots)
        }
    }
    @Test fun rootlessForegroundObservationKeepsVerifiedAppForScreenshotFallback() = runTest {
        val fake = FakeScreen()
        val port = object : ScreenPort by fake {
            override suspend fun snapshot() = fake.snapshot().copy(
                packageName = null, elements = emptyList(), unreadableApp = "com.x", hasWindow = true,
            )
        }
        val result = withContext(admission(false)) { session(port).observe(false) }
        assertEquals(JsonPrimitive(false), result.content["readable"])
        assertEquals(JsonPrimitive(true), result.content["rootless"])
        assertEquals(JsonPrimitive("com.x"), result.content["currentApp"])
        assertTrue(result.content["elements"]!!.jsonArray.isEmpty())
    }

    @Test fun dynamicContentDuringCaptureStillReturnsPixels() = runTest {
        val fake = FakeScreen()
        val port = object : ScreenPort by fake {
            override suspend fun peek() = fake.peek().copy(changedDuringRead = true)
        }
        val result = withContext(admission()) { session(port).observe(false) }
        assertEquals(JsonPrimitive(true), result.content["ok"])
        assertEquals(JsonPrimitive(true), result.content["snapshotPreserved"])
        assertArrayEquals(fake.png, result.images.single())
    }
}
