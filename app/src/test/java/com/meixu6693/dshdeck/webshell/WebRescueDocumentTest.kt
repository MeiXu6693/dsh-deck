package com.meixu6693.dshdeck.webshell

import com.meixu6693.dshdeck.harness.DEFAULT_PROFILE_MANIFEST
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WebRescueDocumentTest {
    private val profile = """
      {"dependencies":{"bad":"1","keep":"2"},"extra":true,
        "dsh":{"profile":{"bundles":["@deepseek-ai/dsh-base","@deepseek-ai/dsh-web-app","keep","bad"]}}}
    """.trimIndent()

    @Test fun disableKeepsInstalledPackagesAndUserFields() {
        val updated = WebRescueDocument.disable(profile, setOf("bad"))
        assertEquals(listOf("keep"), WebRescueDocument.plugins(updated))
        assertTrue(updated.contains("\"extra\": true"))
        assertTrue(updated.contains("\"bad\": \"1\""))
    }

    @Test fun brokenManifestAndValidEmptyListAreDifferent() {
        assertNull(WebRescueDocument.plugins("{"))
        assertNull(WebRescueDocument.plugins("{}"))
        assertEquals(emptyList<String>(), WebRescueDocument.plugins(DEFAULT_PROFILE_MANIFEST))
    }

    @Test fun builtinsAndUnknownNamesCannotBeRemoved() {
        for (name in listOf("new", "@deepseek-ai/dsh-base", "@deepseek-ai/dsh-web-app")) {
            assertThrows(IllegalArgumentException::class.java) {
                WebRescueDocument.disable(profile, setOf(name))
            }
        }
    }
}
