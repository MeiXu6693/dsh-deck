package com.meixu6693.dshdeck.harness

import org.junit.Assert.*
import org.junit.Test

class HarnessSettingCatalogTest {
    @Test fun onlyImplementedOperationsAreAdvertised() {
        val entries = HarnessSettingCatalog.entries
        val writable = setOf(
            "phone.keep_awake", "phone.dark_screen", "phone.mute", "workspace.files",
            "preferences.language", "preferences.appearance", "preferences.accent",
            "preferences.dnd", "preferences.resident", "updates.channel",
        )
        val readOnly = setOf(
            "model.current", "model.accounts", "phone.accessibility", "phone.assistant",
            "phone.notifications", "phone.popup", "phone.background_popup", "tools.bash",
            "updates.app", "updates.harness",
        )
        assertEquals(writable, entries.filter { it.writable }.map { it.id }.toSet())
        assertEquals(readOnly, entries.filterNot { it.writable }.map { it.id }.toSet())
        assertEquals(entries.size, entries.map { it.id }.distinct().size)
        for (entry in entries) {
            when (entry.binding) {
                is SettingBinding.Preference -> assertTrue(entry.choices.isNotEmpty())
                is SettingBinding.Sandbox -> assertEquals("workspace.files", entry.id)
                else -> assertFalse(entry.writable)
            }
        }
    }
}
