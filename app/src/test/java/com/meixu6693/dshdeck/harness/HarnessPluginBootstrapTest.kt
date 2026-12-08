package com.meixu6693.dshdeck.harness

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    @Test
    fun userSpecifiedNonSemverDependenciesAreLeftAlone() = runBlocking {
        val home = temp.newFolder("home-git-spec")
        val runtime = temp.newFolder("runtime-git-spec")
        val profile = File(home, "profiles/web").apply { mkdirs() }
        val bridge = "dsh-deck-bridge"
        val manifest = File(profile, "package.json")
        manifest.writeText("""{"dependencies":{"$bridge":"github:someone/bridge#v1"},"dsh":{"profile":{"bundles":[]}}}""")
        val bootstrap = HarnessPluginBootstrap(home)
        bootstrap.installDefaults(runtime)
        assertTrue(manifest.readText(), manifest.readText().contains("github:someone/bridge#v1"))
    }

    @Test
    fun oldProfilePackagesMigrateToBundlesAndKeepTheUsersSelection() = runBlocking {
        val home = temp.newFolder("home")
        val runtime = temp.newFolder("runtime-with-bundles")
        val profile = File(home, "profiles/web").apply { mkdirs() }
        val manifest = File(profile, "package.json")
        val bridge = "dsh-deck-bridge"
        val touch = "dsh-deck-touch"
        manifest.writeText(
            """{"dependencies":{"$bridge":"0.2.5","another":"1.0.0"},"dsh":{"profile":{"bundles":["another"]}}}""",
        )
        val marker = File(profile, ".deck-default-plugins/$bridge")
        marker.parentFile?.mkdirs()
        marker.writeText("0.2.5\n54\n")
        writePlugin(profile, bridge, "0.2.5", bundle = false)
        val bootstrap = HarnessPluginBootstrap(home)
        assertEquals(setOf(bridge), bootstrap.installDefaults(runtime))

        writePlugin(runtime, bridge, "0.2.6", bundle = true)
        writePlugin(runtime, touch, "0.1.4", bundle = true)
        assertTrue(bootstrap.installDefaults(runtime).isEmpty())
        val migrated = manifest.readText()
        assertTrue(migrated.containsRegexForBundles("another", bridge, touch))
        // 旧写法（裸版本号）必须迁移成 file:，否则 pnpm 会因未发布版本解析失败。
        assertTrue(migrated, Regex("\"$bridge\"\\s*:\\s*\"file:node_modules/$bridge\"").containsMatchIn(migrated))
        assertTrue(migrated, Regex("\"$touch\"\\s*:\\s*\"file:node_modules/$touch\"").containsMatchIn(migrated))
        assertTrue(File(profile, "node_modules/$bridge/cordis.patch.yml").isFile)

        manifest.writeText(migrated.replace(Regex(""",\s*"$touch"(?=\s*])"""), ""))
        val disabled = manifest.readText()
        assertTrue(disabled.containsRegexForBundles("another", bridge))
        assertTrue(bootstrap.installDefaults(runtime).isEmpty())
        assertEquals(disabled, manifest.readText())

        File(profile, "node_modules/$touch").deleteRecursively()
        // 依赖现在写成 file: 形式，测试按新契约删掉这条依赖。
        manifest.writeText(disabled.replace(Regex(""",\s*"$touch"\s*:\s*"file:node_modules/[^"]*""""), ""))
        assertTrue(bootstrap.installDefaults(runtime).isEmpty())
        assertFalse(File(profile, "node_modules/$touch").exists())
    }

    @Test
    fun runtimeSeedDoesNotShadowAnUpdatedProfilePackage() = runBlocking {
        val home = temp.newFolder("home-updated-plugin")
        val runtime = temp.newFolder("runtime-old-plugin")
        val profile = File(home, "profiles/web")
        val plugin = "dsh-deck-touch"
        writePlugin(runtime, plugin, "0.1.5", bundle = true)

        val bootstrap = HarnessPluginBootstrap(home)
        assertTrue(bootstrap.installDefaults(runtime).isEmpty())
        assertFalse(File(runtime, "node_modules/$plugin").exists())
        assertEquals(mapOf(plugin to "0.1.5"), HarnessPluginBootstrap.installedVersions(runtime))

        val manifest = File(profile, "package.json")
        val updated = manifest.readText().replace("0.1.5", "0.1.6")
        manifest.writeText(updated)
        writePlugin(profile, plugin, "0.1.6", bundle = true)

        assertTrue(bootstrap.installDefaults(runtime).isEmpty())
        assertEquals(updated, manifest.readText())
        assertEquals(mapOf(plugin to "0.1.6"), HarnessPluginBootstrap.installedVersions(profile))
        assertFalse(File(runtime, "node_modules/$plugin").exists())
    }

    private fun String.containsRegexForBundles(vararg entries: String): Boolean {
        val expected = entries.joinToString(",\\s*") { Regex.escape("\"$it\"") }
        return Regex(""""bundles"\s*:\s*\[\s*$expected\s*]""").containsMatchIn(this)
    }

    private fun writePlugin(root: File, name: String, version: String, bundle: Boolean) {
        val directory = File(root, "node_modules/$name")
        File(directory, "lib").mkdirs()
        File(directory, "lib/index.js").writeText("export {}")
        File(directory, "lib/client.js").writeText("export {}")
        val declaration = if (bundle) {
            File(directory, "cordis.patch.yml").writeText("- insert: []\n")
            ""","dsh":{"bundle":{"patch":"./cordis.patch.yml"}}"""
        } else ""
        File(directory, "package.json").writeText("""{"name":"$name","version":"$version"$declaration}""")
    }

}
