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

    @Test fun activeDistributionIsConsistentAcrossToolsAndDsh() {
        for ((id, label) in mapOf("appine" to "Debian", "janux" to "Alpine 3.21 + Nix")) {
            val prompts = GuestPrompts(id)
            for (layer in listOf("entries", "tools")) {
                val text = prompts.command(Prompts.read("$layer/run_command.md"))
                assertTrue("$layer/$id", "($label, /bin/sh -lc)" in text)
            }
            val sandbox = prompts.sandbox(Prompts.read("capabilities/sandbox.md"))
            assertTrue(label in sandbox && "{{network}}" in sandbox)
            for (name in listOf("acp", "sdk", "web")) {
                val text = prompts.slot(name)
                assertEquals(id == "appine", "Debian 13" in text)
                assertEquals(id == "janux", "nix shell" in text)
                if (id == "janux") {
                    assertFalse("Debian" in sandbox || "Appine" in text)
                    assertTrue("nix shell" in sandbox && "Phone directories are not mounted in ACP or SDK" in text)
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
        val expected = listOf("appine", "janux").flatMap { id ->
            listOf("os", "names", "environment").map { "$id.$it" }
        } + listOf("assistant", "acp", "sdk", "web")
        assertEquals(expected.sorted(), entries.map { it.first }.sorted())
        assertTrue(entries.all { it.second.isNotBlank() })
    }
}
