package com.meixu6693.dshdeck.harness

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DshHomeStoreMigrationTest {
    private val legacy = """
        - insert:
            - id: deck-cua-preferences
              name: file:///opt/deck-config/deck-cua-preferences.mjs
              disabled: false
    """.trimIndent() + "\n"

    @Test fun removesTheOldSeededPluginButKeepsOtherProfilePatches() {
        val other = "- id: workspace-controller\n  config:\n    documentsDirectory: /workspace\n"
        val cleaned = removeLegacyCuaPreferences(other + "\n" + legacy)
        assertFalse(cleaned.contains("deck-cua-preferences"))
        assertTrue(cleaned.contains("workspace-controller"))
        assertTrue(cleaned.contains("documentsDirectory: /workspace"))
    }

    @Test fun leavesEmptyProfileAsAValidEmptyYamlList() {
        assertEquals("[]\n", removeLegacyCuaPreferences(legacy))
        assertEquals("- id: other\n", removeLegacyCuaPreferences("- id: other\n"))
    }
}
