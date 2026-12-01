package com.meixu6693.dshdeck.harness

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HarnessPluginBootstrapTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun npmRuntimeReadsTheInstalledVersionsOfBothWebPlugins() {
        val runtime = temp.newFolder("runtime")
        val installed = mapOf("dsh-deck-bridge" to "1.2.3", "dsh-deck-touch" to "2.3.4")
        assertFalse(HarnessPluginBootstrap.hasInstalledPlugins(runtime))

        for ((name, version) in installed) {
            val directory = File(runtime, "node_modules/$name")
            File(directory, "lib").mkdirs()
            File(directory, "lib/index.js").writeText("export {}")
            File(directory, "lib/client.js").writeText("export {}")
            File(directory, "package.json").writeText("""{"name":"$name","version":"$version"}""")
        }
        assertEquals(installed, HarnessPluginBootstrap.installedVersions(runtime))

        File(runtime, "node_modules/dsh-deck-touch/lib/client.js").delete()
        assertFalse(HarnessPluginBootstrap.hasInstalledPlugins(runtime))
    }
}
