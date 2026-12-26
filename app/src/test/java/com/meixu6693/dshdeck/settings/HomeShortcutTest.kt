package com.meixu6693.dshdeck.settings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeShortcutTest {
    @Test fun guestImageMustUseTheDedicatedTemporaryFilename() {
        assertTrue(HomeShortcut.validStage("/tmp/deck-icon.aB59Xy02"))
        for (path in listOf("/tmp/deck-icon.123", "/tmp/deck-icon.12345678/x",
            "/tmp/../deck-icon.12345678", "/sdcard/deck-icon.12345678", "content://any")) {
            assertFalse(path, HomeShortcut.validStage(path))
        }
    }

    @Test fun labelsAllowUserTextButNotControlCharacters() {
        assertTrue(HomeShortcut.validName("abc 个人助手 🌙"))
        for (name in listOf("  ", "x\ny", "x\u202ey", "x".repeat(81))) {
            assertFalse(HomeShortcut.validName(name))
        }
    }
}
