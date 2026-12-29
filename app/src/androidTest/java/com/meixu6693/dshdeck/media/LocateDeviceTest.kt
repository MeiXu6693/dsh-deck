package com.meixu6693.dshdeck.media

import com.meixu6693.dshdeck.runAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.meixu6693.dshdeck.cap.phone.a11y.DeviceSupport
import com.meixu6693.dshdeck.cap.phone.a11y.DeviceSupport.SETTINGS
import com.meixu6693.dshdeck.core.model.Part
import com.meixu6693.dshdeck.core.screen.uistate.ActionResult
import com.meixu6693.dshdeck.core.screen.uistate.ScreenSnapshot
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 在虚拟屏的系统设置中，用实际手机工具返回的控件引用打开 WLAN 页。 */
@RunWith(AndroidJUnit4::class)
class LocateDeviceTest {
    private var agent: DeviceSupport.Agent? = null

    @After
    fun tearDown() {
        agent?.release()
    }

    private suspend fun DeviceSupport.Agent.snapUntil(test: (ScreenSnapshot) -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        var s = screen.snapshot()
        while (!test(s) && System.currentTimeMillis() < end) {
            kotlinx.coroutines.delay(200)
            s = screen.snapshot()
        }
        assertTrue("screen never matched: ${s.elements.map { it.name }}", test(s))
    }

    private fun openWlan(read: String) = runBlocking {
        val a = DeviceSupport.newAgent().also { agent = it }
        val opened = a.screen.openApp(SETTINGS)
        assertTrue("openApp: $opened", opened is ActionResult.Ok)
        a.snapUntil { s -> s.elements.any { it.name.trim() == "WLAN" } }
        val tools = DeviceSupport.phoneTools(a.screen)
        val page = tools.runAction(Part.ToolCall("read", read, "{}")).content
        val wlan = page.getValue("elements").jsonArray.map { it.jsonObject }
            .first { it["name"]?.jsonPrimitive?.content?.trim() == "WLAN" }
        val args = JsonObject(mapOf("ref" to wlan.getValue("ref"), "snapshotId" to page.getValue("snapshotId")))
        val tap = tools.runAction(Part.ToolCall("tap", "phone_tap", args.toString())).content
        assertEquals(tap.toString(), "true", tap.getValue("ok").jsonPrimitive.content)
        a.snapUntil { s -> s.elements.any { it.role == "Switch" } }
        Unit
    }

    @Test fun listElementsFindsWlan() = openWlan("phone_list_elements")

    @Test fun observeFindsWlan() = openWlan("phone_observe")
}
