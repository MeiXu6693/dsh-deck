package com.meixu6693.dshdeck.harness

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HarnessPluginBootstrapTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun npmRuntimeRequiresOnlyTheTwoPinnedWebPlugins() {
        val runtime = temp.newFolder("runtime")
        assertEquals(setOf("dsh-deck-bridge", "dsh-deck-touch"), HarnessPluginBootstrap.versions.keys)
        assertFalse(HarnessPluginBootstrap.hasInstalledPlugins(runtime))

        for ((name, version) in HarnessPluginBootstrap.versions) {
            val directory = File(runtime, "node_modules/$name")
            File(directory, "lib").mkdirs()
            File(directory, "lib/index.js").writeText("export {}")
            File(directory, "lib/client.js").writeText("export {}")
            File(directory, "package.json").writeText("""{"name":"$name","version":"$version"}""")
        }
        assertTrue(HarnessPluginBootstrap.hasInstalledPlugins(runtime))

        File(runtime, "node_modules/dsh-deck-touch/lib/client.js").delete()
        assertFalse(HarnessPluginBootstrap.hasInstalledPlugins(runtime))
    }
}
