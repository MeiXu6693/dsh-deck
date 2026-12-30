package com.meixu6693.dshdeck.core.prompt

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GuestPromptsTest {
    private fun GuestPrompts.slot(name: String): String =
        Json.parseToJsonElement(renderHarness("'__DECK_PROMPT_${name}__'")).jsonPrimitive.content

    @Test fun activeDistributionIsConsistentAcrossDshChannels() {
        for (id in listOf("appine", "janux")) {
            val prompts = GuestPrompts(id)
            for (name in listOf("acp", "sdk", "web")) {
                val text = prompts.slot(name)
                assertEquals(id == "appine", "Debian 13" in text)
                assertEquals(id == "janux", "nix shell" in text)
                if (id == "janux") {
                    assertFalse("Debian" in text || "Appine" in text)
                    assertTrue("Phone directories are not mounted in ACP or SDK" in text)
                    assertTrue("/workspace/storage" in text && "originals" in text)
                }
            }
        }
    }

    @Test fun permissionBoundariesStayWithTheirProviders() {
        val prompts = GuestPrompts("janux")
        val web = prompts.slot("web")
        assertTrue("{{workspace}}" in web && "{{policy}}" in web && "Do not retry through shell" in web)
        assertTrue("hand_to_user" in prompts.slot("sdk"))
        assertFalse("hand_to_user" in prompts.slot("acp"))
        assertFalse("terminal_open" in web)
        assertThrows(NoSuchElementException::class.java) { prompts.slot("terminal") }
        assertThrows(NoSuchElementException::class.java) { prompts.slot("retirement") }
        assertThrows(NoSuchElementException::class.java) { prompts.slot("skill") }
        assertThrows(NoSuchElementException::class.java) { prompts.slot("missing") }
        assertThrows(NoSuchElementException::class.java) { GuestPrompts("missing") }
    }

    @Test fun onlyTheRegisteredResourceSuppliesGuestPrompts() {
        val folder = File("src/main/resources/prompts/runtime")
        assertEquals(listOf("guest.md"), folder.list()?.toList())
        val entries = Feedback.parse(Prompts.read("runtime/guest.md"))
        val expected = listOf("appine.environment", "janux.environment", "assistant", "acp", "sdk", "web")
        assertEquals(expected.sorted(), entries.map { it.first }.sorted())
        assertTrue(entries.all { it.second.isNotBlank() })
    }
}
