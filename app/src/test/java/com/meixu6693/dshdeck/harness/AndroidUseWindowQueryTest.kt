package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.core.harness.AndroidUseBounds
import com.meixu6693.dshdeck.core.harness.AndroidUseMetadata
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class AndroidUseWindowQueryTest {
    private fun metadata(
        packageName: String = "com.example.probe",
        user: Int = 0,
        displayId: Int = 2,
        generation: Long = 7,
        windowId: String = "win-1",
        bounds: AndroidUseBounds = AndroidUseBounds(0, 0, 1080, 2400),
    ) = AndroidUseMetadata(
        packageName, user, displayId, generation, windowId, 1080, 2400, bounds, "instance-1",
    )

    private fun errorCode(result: kotlinx.serialization.json.JsonObject): String? =
        (result["error"] as? JsonPrimitive)?.content

    @Test
    fun `success returns only minimal window fields and reads twice`() = runBlocking {
        val target = metadata()
        var reads = 0
        val result = AndroidUseWindowQuery.queryWindows(
            target,
            { reads++; target },
            { true },
        )
        assertEquals(2, reads)
        assertEquals(JsonPrimitive(true), result.content["ok"])
        assertEquals(setOf("ok", "windows"), result.content.keys)
        val windows = result.content["windows"] as JsonArray
        assertEquals(1, windows.size)
        val window = windows[0] as JsonObject
        assertEquals("win-1", (window["windowId"] as JsonPrimitive).content)
        assertEquals("com.example.probe", (window["appName"] as JsonPrimitive).content)
        assertEquals("", (window["title"] as JsonPrimitive).content)
        assertEquals(JsonPrimitive(true), window["isOnScreen"])
        assertEquals(JsonNull, window["onCurrentSpace"])
        assertEquals(target.bounds.toJson(), window["bounds"])
        for (key in listOf("tree", "elements", "snapshotId", "currentApp", "images")) {
            assertFalse("unexpected $key", result.content.containsKey(key))
        }
    }

    @Test
    fun `permission failures are checked before and after reads`() = runBlocking {
        val target = metadata()
        var reads = 0
        val denied = AndroidUseWindowQuery.queryWindows(target, { reads++; target }, { false })
        assertEquals("phone_permission_changed", errorCode(denied.content))
        assertEquals(0, reads)

        var allowed = true
        var count = 0
        val revoked = AndroidUseWindowQuery.queryWindows(
            target,
            {
                count++
                if (count == 2) allowed = false
                target
            },
            { allowed },
        )
        assertEquals("phone_permission_changed", errorCode(revoked.content))
        assertEquals(2, count)
    }

    @Test
    fun `unavailable metadata and identity or window changes fail closed`() = runBlocking {
        val target = metadata()
        assertEquals(
            "phone_metadata_unavailable",
            errorCode(AndroidUseWindowQuery.queryWindows(target, { null }, { true }).content),
        )
        assertEquals(
            "phone_target_changed",
            errorCode(AndroidUseWindowQuery.queryWindows(target, { target.copy(packageName = "com.other.app") }, { true }).content),
        )
        assertEquals(
            "phone_target_changed",
            errorCode(AndroidUseWindowQuery.queryWindows(target, { target.copy(user = 1) }, { true }).content),
        )
        assertEquals(
            "phone_target_changed",
            errorCode(AndroidUseWindowQuery.queryWindows(target, { target.copy(displayId = 3) }, { true }).content),
        )
        assertEquals(
            "phone_target_changed",
            errorCode(AndroidUseWindowQuery.queryWindows(target, { target.copy(displayInstance = "instance-2") }, { true }).content),
        )
        assertEquals(
            "phone_screen_changed",
            errorCode(AndroidUseWindowQuery.queryWindows(target, { target.copy(generation = 8) }, { true }).content),
        )
        assertEquals(
            "phone_screen_changed",
            errorCode(AndroidUseWindowQuery.queryWindows(target, { target.copy(windowId = "win-2") }, { true }).content),
        )
        assertEquals(
            "phone_screen_changed",
            errorCode(AndroidUseWindowQuery.queryWindows(target, { target.copy(bounds = AndroidUseBounds(1, 0, 1080, 2400)) }, { true }).content),
        )
    }

    @Test
    fun `a change between the two reads is rejected`() = runBlocking {
        val target = metadata()
        var reads = 0
        val result = AndroidUseWindowQuery.queryWindows(
            target,
            {
                reads++
                if (reads == 1) target else target.copy(windowId = "win-2")
            },
            { true },
        )
        assertEquals("phone_screen_changed", errorCode(result.content))
        assertEquals(2, reads)
    }
}
