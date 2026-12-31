package com.meixu6693.dshdeck.harness

import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class DshInstallTest {
    @Test fun activationFollowsVerificationOnlyOnce() = runBlocking {
        val events = mutableListOf<String>()
        val digest = "c".repeat(64)
        installVerifiedRelease("base", "0.2.2", HarnessChannel.Alpha, { selected ->
            assertEquals(digest, selected.identity.payloadSha256)
            assertEquals("base", selected.generation)
            assertEquals(events.single(), selected.root)
            events += "active"
        }) { root ->
            assertTrue(root.matches(Regex("/opt/deck-releases/[0-9a-f]{32}")))
            events += root
            digest
        }
        assertEquals(listOf("active"), events.drop(1))
    }

    @Test fun failedOrCancelledInstallLeavesSelectionUntouched() {
        var writes = 0
        fun install(block: suspend (String) -> String) = runBlocking {
            installVerifiedRelease("base", "0.3.0-alpha.1", HarnessChannel.Alpha, { writes++ }, block)
        }
        assertThrows(IllegalStateException::class.java) { install { error("verify failed") } }
        assertThrows(IllegalArgumentException::class.java) { install { "corrupt" } }
        assertThrows(CancellationException::class.java) { install { throw CancellationException("cancelled") } }
        assertEquals(0, writes)
    }

    private val input = Json.parseToJsonElement(java.io.File("../tools/harness/package.json").readText()).jsonObject
    private val dependencies = input.getValue("dependencies").jsonObject
    private val bytes = java.io.File("../tools/harness/package-lock.json").readBytes()
    private val recipe = Json.parseToJsonElement(java.io.File("../tools/janux/runtime.json").readText()).jsonObject
    private val pin = recipe.getValue("installLock").jsonObject.getValue("sha256").jsonPrimitive.content

    @Test fun channelChangesOnlyDshAndRetainsTheOtherPins() {
        val dsh = "@deepseek-ai/dsh"
        for ((tag, version) in listOf("latest" to "93.0.2", "alpha" to "97.3.0-alpha.1")) {
            val channel = checkNotNull(HarnessChannel.fromTag(tag))
            assertEquals(tag, channel.tag)
            val plan = DshInstall.plan(version, bytes, pin)
            val manifest = Json.parseToJsonElement(plan.manifest.decodeToString()).jsonObject
            val deps = manifest.getValue("dependencies").jsonObject
            assertEquals(version, deps.getValue(dsh).jsonPrimitive.content)
            assertEquals(dependencies - dsh, deps - dsh)
            assertEquals(setOf("koffi"), manifest.getValue("overrides").jsonObject.keys)
            assertNull(plan.lock)
            val pins = Json.parseToJsonElement(plan.pins).jsonObject
            assertEquals(deps, pins.getValue("dependencies"))
            assertEquals(deps.keys - dsh, pins.getValue("integrity").jsonObject.keys)
            val children = pins.getValue("children").jsonObject
            val packages = Json.parseToJsonElement(bytes.decodeToString()).jsonObject.getValue("packages").jsonObject
            val provider = packages.getValue("node_modules/dsh-deck-bridge/node_modules/dsh-cua-android").jsonObject
            assertEquals(setOf("dsh-cua-android"), children.keys)
            assertEquals(provider.getValue("version"), children.getValue("dsh-cua-android"))
        }
        for (bad in listOf("", "latest", "../dsh", "file:/tmp/p", "1.0.1 x", "https://invalid")) {
            assertThrows(IllegalArgumentException::class.java) { DshInstall.plan(bad, bytes, pin) }
        }
    }

    @Test fun firstInstallFollowsRegistrySeedIndependentlyOfDsh() {
        val original = DshInstall.installedBundle(bytes, pin)
        val dsh = dependencies.getValue("@deepseek-ai/dsh").jsonPrimitive.content
        for (release in listOf("88.0.0-dev.12", "88.0.0")) {
            val seed = original.copy(release = release, integrity = "sha512-" + "A".repeat(86) + "==")
            val plan = DshInstall.plan(dsh, bytes, pin, seed)
            val pins = Json.parseToJsonElement(plan.pins).jsonObject
            assertEquals(release, pins.getValue("dependencies").jsonObject.getValue(DshInstall.BUNDLE_NAME).jsonPrimitive.content)
            assertEquals(seed.integrity, pins.getValue("integrity").jsonObject.getValue(DshInstall.BUNDLE_NAME).jsonPrimitive.content)
            assertNull(plan.lock)
        }
        assertThrows(IllegalArgumentException::class.java) { original.copy(integrity = "") }
        assertThrows(IllegalArgumentException::class.java) { original.copy(children = emptyMap()) }
        assertThrows(IllegalArgumentException::class.java) {
            original.copy(children = mapOf("dsh-cua-android" to "latest"))
        }
        val extended = original.copy(children = original.children + ("extra-provider" to "1.0.0"))
        val pins = Json.parseToJsonElement(DshInstall.plan(dsh, bytes, pin, extended).pins).jsonObject
        assertEquals(setOf("dsh-cua-android"), pins.getValue("children").jsonObject.keys)
    }

    @Test fun selectionRequiresSuccessfulInstallForThisStore() {
        val root = Files.createTempDirectory("dsh-select").toFile()
        try {
            val file = root.resolve("selection.json")
            assertNull(DshSelection.load(file, "base"))
            file.writeText("""{"version":"base","installedAt":1}""")
            assertNull(DshSelection.load(file, "base"))
            val candidate = DshSelection("base", "a".repeat(32),
                HarnessRuntimeIdentity("0.3.0-alpha.1", "b".repeat(64), HarnessChannel.Alpha))
            assertEquals("/opt/deck-releases/" + "a".repeat(32), candidate.root)
            candidate.save(file)
            assertEquals(candidate, DshSelection.load(file, "base"))
            assertNull(DshSelection.load(file, "reinstalled"))
            assertThrows(IllegalArgumentException::class.java) { candidate.copy(id = "../../other").save(file) }
            assertEquals(candidate, DshSelection.load(file, "base"))
            file.writeText("{")
            assertNull(DshSelection.load(file, "base"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun onlyTheMatchingValidatedLockEnablesCi() {
        val version = dependencies.getValue("@deepseek-ai/dsh").jsonPrimitive.content
        val plan = DshInstall.plan(version, bytes, pin)
        assertEquals(input, Json.parseToJsonElement(plan.manifest.decodeToString()))
        assertArrayEquals(bytes, plan.lock)
        assertThrows(IllegalArgumentException::class.java) { DshInstall.plan(version, bytes + 32.toByte(), pin) }
        assertThrows(IllegalArgumentException::class.java) { DshInstall.plan("99.0.0", bytes, "0".repeat(64)) }
        for (locked in listOf(true, false)) {
            val cmd = DshInstall.npm("https://registry.npmjs.org", locked)
            assertEquals(if (locked) "ci" else "install", cmd[1])
            val retry = DshInstall.npm("https://registry.npmjs.org", locked, refresh = true)
            assertEquals(!locked, "--prefer-online" in retry)
            assertEquals(locked, "--prefer-offline" in retry)
            assertTrue("--ignore-scripts" in retry)
            for (arg in listOf("--ignore-scripts", "--include=optional", "--no-audit", "--timing",
                "--prefer-offline", "--replace-registry-host=npmjs")) assertTrue(arg in cmd)
        }
    }
}
