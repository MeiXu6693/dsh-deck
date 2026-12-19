package com.meixu6693.dshdeck.harness

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.meixu6693.dshdeck.core.harness.PhoneCapabilities
import com.meixu6693.dshdeck.core.harness.TargetPolicy
import com.meixu6693.dshdeck.core.screen.uistate.ElementLocator
import com.meixu6693.dshdeck.cap.phone.a11y.sameTargetSemantics
import com.meixu6693.dshdeck.cap.phone.a11y.targetRequestSource
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TargetValidationDeviceTest {
    @Test
    fun capabilitiesAdvertiseTargetValidationVersionOne() {
        val payload = PhoneCapabilities.payload(listOf("phone_list_elements", "phone_tap"))
        assertEquals(1, payload["targetValidationVersion"]!!.jsonPrimitive.content.toInt())
        assertEquals("1", payload["schemaVersion"]!!.jsonPrimitive.content)
        assertFalse(payload.containsKey("androidUseVersion"))
    }

    @Test
    fun targetModesAreStrictlyBoundToTheirTools() {
        val windows = buildJsonObject {
            putJsonObject("targetValidation") { put("version", 1); put("mode", "windows") }
        }
        val input = buildJsonObject {
            putJsonObject("targetValidation") { put("version", 1); put("mode", "input") }
        }
        assertEquals("windows", PhoneCapabilities.parseTargetMode(windows, "phone_list_elements"))
        assertEquals("input", PhoneCapabilities.parseTargetMode(input, "phone_tap"))
        var rejected = false
        try {
            PhoneCapabilities.parseTargetMode(windows, "phone_tap")
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        assertTrue(rejected)
        rejected = false
        try {
            PhoneCapabilities.parseTargetMode(input, "phone_list_elements")
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        assertTrue(rejected)
    }

    @Test
    fun doubleSourceAndTargetSemanticsAreEnforced() {
        assertEquals("element", targetRequestSource(TargetPolicy.Action.DOUBLE, "@e1", "snap-1", null, null))
        assertEquals("coordinate", targetRequestSource(TargetPolicy.Action.DOUBLE, null, null, 100, 200))
        val original = ElementLocator("Button", "购买", "id/buy", 100, 200, "商品A")
        assertTrue(sameTargetSemantics(original, "state", "商品A\u001f¥10", original.copy(centerX = 120), "state", "商品A\u001f¥10"))
        assertTrue(!sameTargetSemantics(original, "state", "商品A\u001f¥10", original, "state", "商品A\u001f¥12"))
        assertTrue(!sameTargetSemantics(original, "state", "商品A\u001f¥10", original, "state,checked", "商品A\u001f¥10"))
    }

    @Test
    fun instrumentationTargetIsAvailableForManualMatrix() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assertTrue(instrumentation.targetContext.packageName.isNotEmpty())
    }
}
