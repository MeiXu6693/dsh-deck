package com.meixu6693.dshdeck.harness

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HarnessPluginBootstrapTest {
    @Test
    fun bundleNameAndManifestAgree() {
        assertEquals("dsh-deck-bridge", HarnessPluginBootstrap.bundleName)
        val manifest = DshInstall.manifest("0.1.0", HarnessPluginBootstrap.bundleName).decodeToString()
        assertTrue(manifest.contains("\"dsh-deck-bridge\":\"latest\""))
    }
}
