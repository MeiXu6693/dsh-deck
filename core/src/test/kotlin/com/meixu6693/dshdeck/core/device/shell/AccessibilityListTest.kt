package com.meixu6693.dshdeck.core.device.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityListTest {
    private val deck = PermissionCommands.accessibilityService("com.meixu6693.dshdeck")
    private val deckLong = "com.meixu6693.dshdeck/com.meixu6693.dshdeck.a11y.DeckAccessibilityService"
    private val other = "com.example.reader/.ReaderService"
    private val other2 = "org.sample.keys/org.sample.keys.KeyService"

    @Test
    fun emptyOrUnsetValues() {
        listOf(null, "", "   ", "null", "null\n", ":", " : ").forEach { raw ->
            assertEquals("raw=$raw", emptyList<String>(), AccessibilityList.entries(raw))
            assertFalse(AccessibilityList.contains(raw, deck))
            assertEquals(deck, AccessibilityList.with(raw, deck))
            assertEquals("", AccessibilityList.without(raw, deck))
        }
    }

    @Test
    fun appendKeepsOtherServicesInOrder() {
        assertEquals("$other:$deck", AccessibilityList.with(other, deck))
        assertEquals("$other:$other2:$deck", AccessibilityList.with("$other:$other2\n", deck))
    }

    @Test
    fun alreadyPresentIsNotDuplicated() {
        assertEquals("$other:$deck", AccessibilityList.with("$other:$deck", deck))
        // 系统里存的是完整类名写法,也算已经有了
        assertEquals("$deckLong:$other", AccessibilityList.with("$deckLong:$other", deck))
        assertTrue(AccessibilityList.contains(deckLong, deck))
    }

    @Test
    fun removeKeepsOthersAndHandlesBothSpellings() {
        assertEquals("$other:$other2", AccessibilityList.without("$other:$deck:$other2", deck))
        assertEquals(other, AccessibilityList.without("$deckLong:$other", deck))
        assertEquals(other, AccessibilityList.without(other, deck))
        assertEquals("", AccessibilityList.without(deck, deck))
    }

    @Test
    fun strayColonsAndSpacesAreCleanedUp() {
        assertEquals("$other:$other2:$deck", AccessibilityList.with(":$other:: $other2 :", deck))
        assertEquals("$other:$other2", AccessibilityList.without("$other::$deck:$other2:", deck))
    }

    @Test
    fun differentServiceOfSamePackageIsNotConfused() {
        val sibling = "com.meixu6693.dshdeck/.a11y.OtherService"
        assertFalse(AccessibilityList.contains(sibling, deck))
        assertEquals(sibling, AccessibilityList.without("$sibling:$deck", deck))
    }
}
