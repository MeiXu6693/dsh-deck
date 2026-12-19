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

    @Test fun installerChecksTheReleasedBundleAndProviderTogether() {
        assertTrue(DshInstall.verify.contains("""bridge.version !== "0.6.4" """.trimEnd()))
        assertTrue(DshInstall.verify.contains("""manifest.version !== "0.1.2" """.trimEnd()))
    }

    @Test fun selectedChannelUsesExactVersionAndNoScripts() {
        for ((tag, version) in listOf("latest" to "0.2.2", "alpha" to "0.3.0-alpha.1")) {
            val channel = checkNotNull(HarnessChannel.fromTag(tag))
            assertEquals(tag, channel.tag)
            val manifest = Json.parseToJsonElement(DshInstall.manifest(version, "dsh-deck-bridge").decodeToString()).jsonObject
            val deps = manifest.getValue("dependencies").jsonObject
            assertEquals(version, deps.getValue("@deepseek-ai/dsh").jsonPrimitive.content)
            assertEquals("0.6.4", deps.getValue("dsh-deck-bridge").jsonPrimitive.content)
            assertEquals("11.29.0", deps.getValue("pnpm").jsonPrimitive.content)
            assertEquals("3.1.3", deps.getValue("koffi").jsonPrimitive.content)
            val command = DshInstall.npm("https://registry.npmjs.org")
            assertEquals(listOf("./bin/npm", "install"), command.take(2))
            assertTrue("--ignore-scripts" in command)
            assertFalse(command.any { it.contains("0.2.2-rc.5") })
        }
        for (bad in listOf("", "latest", "../dsh", "file:/tmp/p", "1.0.1 x", "https://invalid")) {
            assertThrows(IllegalArgumentException::class.java) { DshInstall.manifest(bad, "dsh-deck-bridge") }
        }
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
        val version = "0.3.0-rc.4"
        val bytes = java.io.File("../tools/harness/package-lock.json").readBytes()
        val recipe = Json.parseToJsonElement(java.io.File("../app/src/main/assets/appine/MANIFEST.json").readText()).jsonObject
        val pin = recipe.getValue("installLock").jsonObject.getValue("sha256").jsonPrimitive.content
        val input = java.io.File("../tools/harness/package.json").readText()
        assertEquals(Json.parseToJsonElement(input),
            Json.parseToJsonElement(DshInstall.manifest(version, DshInstall.BUNDLE_NAME).decodeToString()))
        assertTrue(DshInstall.matchesLock(bytes, pin, version))
        assertFalse(DshInstall.matchesLock(bytes, pin, "0.3.0-alpha.1"))
        assertThrows(IllegalArgumentException::class.java) { DshInstall.matchesLock(bytes + 32.toByte(), pin, version) }
        for (locked in listOf(true, false)) {
            val cmd = DshInstall.npm("https://registry.npmjs.org", locked)
            assertEquals(if (locked) "ci" else "install", cmd[1])
            for (arg in listOf("--ignore-scripts", "--include=optional", "--no-audit", "--timing",
                "--prefer-offline", "--replace-registry-host=npmjs")) assertTrue(arg in cmd)
        }
    }
}
