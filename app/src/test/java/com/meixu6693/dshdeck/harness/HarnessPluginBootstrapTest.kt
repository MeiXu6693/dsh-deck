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
    fun npmRuntimeReadsTheThreeIndependentDeckPlugins() {
        val runtime = temp.newFolder("runtime")
        val installed = linkedMapOf(
            "dsh-deck-bridge" to "1.2.3",
            "dsh-deck-touch" to "0.2.5",
            "dsh-deck-phone" to "0.1.2",
        )
        assertFalse(HarnessPluginBootstrap.hasInstalledPlugins(runtime))

        for ((name, version) in installed) {
            writePlugin(runtime, name, version, bundle = false, client = name != "dsh-deck-phone")
        }
        assertEquals(installed, HarnessPluginBootstrap.installedVersions(runtime))

        // phone 只有服务端入口，没有 client.js；缺一个入口才应判定安装不完整。
        File(runtime, "node_modules/dsh-deck-phone/lib/index.js").delete()
        assertFalse(HarnessPluginBootstrap.hasInstalledPlugins(runtime))
    }

    @Test
    fun singleBundleMarkersAreResetOnlyOnce() = runBlocking {
        val home = temp.newFolder("home-split")
        val profile = File(home, "profiles/web").apply { mkdirs() }
        val markers = File(profile, ".deck-default-plugins").apply { mkdirs() }
        for (name in HarnessPluginBootstrap.names) File(markers, name).writeText("0.3.25\nprofile-bundle\n")

        val bootstrap = HarnessPluginBootstrap(home)
        assertTrue(bootstrap.resetSplitMarkers())
        for (name in HarnessPluginBootstrap.names) {
            assertFalse("$name marker", File(markers, name).exists())
        }
        // 第二次调用不再改动，用户之后在插件页里的启停由新增的标记继续生效。
        File(markers, "dsh-deck-phone").writeText("0.1.2\nprofile-bundle\n")
        assertFalse(bootstrap.resetSplitMarkers())
        assertTrue(File(markers, "dsh-deck-phone").isFile)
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
        assertTrue(bootstrap.installDefaults(runtime).isEmpty())
        val migrated = manifest.readText()
        assertTrue(migrated.containsRegexForBundles("another", bridge))
        // 旧写法（裸版本号）必须迁移成 file:，否则 pnpm 会因未发布版本解析失败。
        assertTrue(migrated, Regex("\"$bridge\"\\s*:\\s*\"file:node_modules/$bridge\"").containsMatchIn(migrated))
        assertTrue(File(profile, "node_modules/$bridge/cordis.patch.yml").isFile)

        // 从 bundles 里去掉组合包后，重复调用不应把它加回来（用户选择优先）。
        manifest.writeText(migrated.replace(Regex(""",\s*"$bridge"(?=\s*])"""), ""))
        val disabled = manifest.readText()
        assertTrue(disabled.containsRegexForBundles("another"))
        assertTrue(bootstrap.installDefaults(runtime).isEmpty())
        assertEquals(disabled, manifest.readText())
    }

    @Test
    fun runtimeSeedDoesNotShadowAnUpdatedProfilePackage() = runBlocking {
        val home = temp.newFolder("home-updated-plugin")
        val runtime = temp.newFolder("runtime-old-plugin")
        val profile = File(home, "profiles/web")
        val plugin = "dsh-deck-bridge"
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

    private fun writePlugin(root: File, name: String, version: String, bundle: Boolean, client: Boolean = true) {
        val directory = File(root, "node_modules/$name")
        File(directory, "lib").mkdirs()
        File(directory, "lib/index.js").writeText("export {}")
        if (client) File(directory, "lib/client.js").writeText("export {}")
        val declaration = if (bundle) {
            File(directory, "cordis.patch.yml").writeText("- insert: []\n")
            ""","dsh":{"bundle":{"patch":"./cordis.patch.yml"}}"""
        } else ""
        File(directory, "package.json").writeText("""{"name":"$name","version":"$version"$declaration}""")
    }

}
