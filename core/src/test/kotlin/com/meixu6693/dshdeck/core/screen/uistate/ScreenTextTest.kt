package com.meixu6693.dshdeck.core.screen.uistate

import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class ScreenTextTest {
    private fun el(n: Int, name: String = "项$n", clickable: Boolean = true, rid: String? = null) =
        UiElement("@e$n", "button", name, 540, 120, listOf(0, 0, 999, 999), rid, clickable, false, false)

    private fun snap(vararg e: UiElement) = ScreenSnapshot("sid", "pkg", e.toList(), 1080, 2400)

    @Test fun rendersOnlyMeaningfulNodes() {
        val out = ScreenText.render(snap(el(1, "搜索"), el(2, "", clickable = false)))
        assertTrue("@e1" in out); assertFalse("@e2" in out)
    }

    @Test fun lineFormat() {
        assertEquals("@e1 button \"搜索\" (500,50)", ScreenText.render(snap(el(1, "搜索"))))
    }

    @Test fun truncatesToBudget() {
        val s = snap(*(1..500).map { el(it) }.toTypedArray())
        val out = ScreenText.render(s, 1000)
        assertTrue(out.length <= 1000)
        val m = Regex("…(\\d+) more nodes not shown; scroll or narrow the range$").find(out)!!
        assertEquals(500, out.lines().size - 1 + m.groupValues[1].toInt())
    }

    @Test fun jsonElementsShapeAndCap() {
        val (arr, truncated) = ScreenJson.elements(snap(el(1, rid = "a:id/x"), el(2), el(3, "", clickable = false)), 1)
        assertEquals(1, arr.size); assertEquals(1, truncated)
        val o = arr[0].jsonObject
        assertEquals("@e1", o["ref"]!!.jsonPrimitive.content)
        assertEquals("a:id/x", o["resourceId"]!!.jsonPrimitive.content)
        // 像素 (540,120) 在 1080x2400 上,与 tap 坐标同为 0–999
        assertEquals(500, o["center"]!!.jsonObject["x"]!!.jsonPrimitive.content.toInt())
        assertEquals(50, o["center"]!!.jsonObject["y"]!!.jsonPrimitive.content.toInt())
    }

    @Test fun normalizeClampsAndMaps() {
        assertEquals(0, normalize(0, 1080)); assertEquals(999, normalize(1079, 1080))
        assertEquals(0, normalize(-5, 1080)); assertEquals(999, normalize(5000, 1080))
        assertEquals(500, normalize(540, 1080))
    }

    @Test fun hintTextIsMarkedSoItIsNotMistakenForTypedText() {
        val field = UiElement("@e1", "EditText", "热词示例", 540, 120, listOf(0, 0, 999, 99), null, true, true, false, hint = true)
        val typed = field.copy(ref = "@e2", name = "咖啡", hint = false)
        val (arr, _) = ScreenJson.elements(snap(field, typed), 10)
        assertEquals("true", arr[0].jsonObject["hint"]!!.jsonPrimitive.content)
        assertFalse(arr[1].jsonObject.containsKey("hint"))
        assertTrue(ScreenText.render(snap(field)).contains("hint"))
    }

    @Test fun jsonElementsCarryInteractionStateAndActionableAncestorFromTheSameSnapshot() {
        val close = UiElement(
            "@e1", "button", "Close", 540, 120, listOf(0, 0, 999, 99), null,
            true, true, false, focused = true,
            states = setOf("disabled", "checked", "selected", "expanded"),
        )
        val label = UiElement("@e2", "text", "Label", 540, 120, listOf(0, 0, 999, 99), null, false, false, false)
        val window = UiWindowTree(
            id = 1, type = "application", layer = 1, title = "Probe", packageName = "pkg",
            active = true, focused = true,
            nodes = listOf(UiTreeNode(
                role = "button", bounds = listOf(0, 0, 999, 99), ref = "@e1", clickable = true,
                children = listOf(UiTreeNode(role = "text", bounds = listOf(0, 0, 999, 99), ref = "@e2")),
            )),
        )
        val snapshot = ScreenSnapshot("sid", "pkg", listOf(close, label), 1080, 2400, windows = listOf(window))
        val (arr, _) = ScreenJson.elements(snapshot, 10)
        val first = arr[0].jsonObject
        assertEquals("true", first["clickable"]!!.jsonPrimitive.content)
        assertEquals("true", first["editable"]!!.jsonPrimitive.content)
        assertEquals("true", first["focused"]!!.jsonPrimitive.content)
        assertEquals("false", first["enabled"]!!.jsonPrimitive.content)
        assertEquals("true", first["checked"]!!.jsonPrimitive.content)
        assertEquals("true", first["selected"]!!.jsonPrimitive.content)
        assertEquals("true", first["expanded"]!!.jsonPrimitive.content)
        val second = arr[1].jsonObject
        assertEquals("@e1", second["actionableParent"]!!.jsonPrimitive.content)
        assertFalse(second.containsKey("clickable"))
    }
}
