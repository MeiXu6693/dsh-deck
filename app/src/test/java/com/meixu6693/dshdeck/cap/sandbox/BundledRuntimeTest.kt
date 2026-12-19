package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/** Checks the fixed Appine inputs against the manifests, package lock and asset paths. */
class BundledRuntimeTest {
    private fun sha(file: File): String = MessageDigest.getInstance("SHA-256").let { md ->
        file.inputStream().use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }

    @Test
    fun firstRunRecipeOnlyShipsVerifiedNativeCode() {
        val root = File("src/main/assets/appine")
        assertEquals(setOf("MANIFEST.json", "init.sh"), root.list()!!.toSet())
        val m = Json.parseToJsonElement(File(root, "MANIFEST.json").readText()).jsonObject
        fun field(name: String) = m.getValue(name).jsonPrimitive.content
        assertEquals("arm64-v8a", field("abi"))
        assertEquals("npm-on-first-choice", field("dshInstall"))
        assertEquals("147", field("nodeAbi"))
        assertFalse("dsh" in m || "pnpm" in m)
        val lock = File("../tools/harness/package-lock.json")
        assertEquals(m.getValue("installLock").jsonObject.getValue("sha256").jsonPrimitive.content, sha(lock))
        assertEquals(BuildConfig.INSTALL_LOCK_SHA, sha(lock))
        assertFalse(File("src/main/assets/harness/package-lock.json").exists())
        val packages = m.getValue("packages").jsonArray.map { it.jsonPrimitive.content }
        assertTrue(packages.containsAll(listOf("ca-certificates", "git", "gh", "bash",
            "ripgrep", "python3", "python3-pil", "python3-pypdf", "bubblewrap")))
        assertTrue(packages.none { it in setOf("npm", "pnpm", "koffi", "dsh") })
        val image = m.getValue("rootfs").jsonObject
        assertEquals(BundledRuntime.SHA256, image.getValue("sha256").jsonPrimitive.content)
        assertEquals(BundledRuntime.BYTES, image.getValue("bytes").jsonPrimitive.content.toLong())
        assertTrue(BundledRuntime.SHA256.matches(Regex("[0-9a-f]{64}")))
        assertTrue(BundledRuntime.BYTES in 1..(128L shl 20))
        assertTrue(m.getValue("mirrors").jsonArray.all { it.jsonPrimitive.content.startsWith("https://") })
        val init = File(root, "init.sh").readText()
        assertFalse(init.contains("timeout \"\$limit\""))
        assertTrue(init.contains("Acquire::https::Timeout=20"))
        assertTrue(init.contains("--download-only"))
        assertTrue(init.contains("--no-download"))
        assertFalse(init.contains("mirrors.sh"))
        assertFalse(init.contains("npm_config_registry"))
        assertTrue(init.contains("DECK_BWRAP_OK"))
        assertTrue(init.contains("--ro-bind"))
        val lib = File("src/main/jniLibs/arm64-v8a/libappine.so")
        assertEquals(BundledRuntime.LIBAPPINE_BYTES, lib.length())
        assertEquals(BundledRuntime.LIBAPPINE_SHA256, sha(lib))
    }

    @Test
    fun generationCannotMixLegacyAndCurrentMarkers() {
        with(BundledRuntime) {
            assertTrue(compatible(VERSION, SHA256, LIBAPPINE_SHA256))
            assertTrue(compatible(VERSION, "dfb68c024d5cdf4872bb7f0be8d63874aa6d0b7a0050f1b06169573e34ea543a", LIBAPPINE_SHA256))
            assertTrue(compatible(VERSION, "d75017dde61b0edfe20d80d57540c7039931476d7721d127a7f5c5f5bfd343c3", LIBAPPINE_SHA256))
            assertFalse(compatible("other", "dfb68c024d5cdf4872bb7f0be8d63874aa6d0b7a0050f1b06169573e34ea543a", LIBAPPINE_SHA256))
            assertFalse(compatible("alpine325-node26-r2", SHA256, LIBAPPINE_SHA256))
            assertFalse(compatible("debian13-node26-lab1", SHA256, LIBAPPINE_SHA256))
            assertFalse(compatible(VERSION, "bad", LIBAPPINE_SHA256))
            assertFalse(compatible(VERSION, SHA256, "bad"))
        }
    }

    @Test
    fun onlyCurrentGenerationIsReady() {
        val ready = SandboxStatus.Ready(network = true)
        assertTrue(RuntimePreparer.needsWork(ready, "alpine325-node26-r2", BundledRuntime.VERSION, skipBroken = false))
        assertFalse(RuntimePreparer.needsWork(ready, BundledRuntime.VERSION, BundledRuntime.VERSION, skipBroken = false))
        assertTrue(RuntimePreparer.needsWork(ready, "unknown-runtime", BundledRuntime.VERSION, skipBroken = false))
    }

    @Test
    fun oldRuntimeAssetsAreGone() {
        for (path in listOf(
            "src/main/assets/runtime/rootfs.tar.xz",
            "src/main/assets/runtime/rootfs-x86_64.tar.xz",
            "src/main/assets/harness/android/pty.node",
            "src/main/assets/harness/deck-native-addons.cjs",
            "src/main/jniLibs/arm64-v8a/libnodebionic.so",
            "src/main/jniLibs/arm64-v8a/libproot.so",
            "src/main/jniLibs/arm64-v8a/libabwrap.so",
        )) assertFalse(path, File(path).exists())
        assertTrue(File("src/main/jniLibs/arm64-v8a/libappine.so").isFile)
        assertFalse(File("src/main/assets/appine/rootfs.tgz").isFile)
        assertFalse(File("src/main/assets/harness/pnpm.zip").exists())
    }

    @Test
    fun nativeMirrorsKeepOneSignedIndexAndSuperviseOnlyDownloads() {
        val initFile = File("src/main/assets/appine/init.sh")
        val init = initFile.readText()
        for (token in listOf(
            "index|fetch|finish",
            "mirror+file:/etc/apt/deck-main.list",
            "mirror+file:/etc/apt/deck-security.list",
            "Signed-By: /usr/share/keyrings/debian-archive-keyring.pgp",
            "DECK_APT_SAMPLE",
            "APT::Status-Fd=3",
            "DECK_APT_RETRY",
            "DECK_APT_FAIL",
            "DECK_APT_DOWNLOADED",
            "DECK_APT_UNPACK",
            "DECK_APT_INSTALLED",
            "DECK_BWRAP_OK",
            "DECK_DEBIAN_OK",
            "can_switch",
            "131072",
            "kill -TERM",
            "wait \"\$child\"",
            "low_windows=0",
            "\"\$low_windows\" -ge 2",
            "-ge 30",
            "last_progress",
            "du -sb",
            "apt-cache --no-all-versions show gh:arm64",
            "priority:",
            "Acquire::https::Timeout=20",
            "Acquire::Retries=1",
            "--download-only",
            "--no-download",
        )) {
            assertTrue("init.sh missing $token", init.contains(token))
        }
        assertFalse(init.contains("--print-uris"))
        assertFalse(init.contains("stat -c"))
        assertTrue(init.indexOf("wait \"\$child\"") < init.indexOf("--no-download"))
        assertFalse("never eval plan output", init.contains("eval "))
        assertFalse("fixed 45% progress must be gone", init.contains("45%"))

        val process = ProcessBuilder("/bin/sh", "-n", initFile.path).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        assertEquals(output, 0, process.waitFor())
    }

    @Test
    fun runtimeProgressCarriesStructuredStagesWithCompatibleDefaults() {
        val legacy = RuntimeProgress(percent = 25)
        assertNull(legacy.stage)
        assertNull(legacy.totalBytes)
        assertNull(legacy.bytesPerSecond)
        assertNull(legacy.attempt)
        assertNull(legacy.retryReason)
        assertEquals(0.25f, legacy.fraction!!, 0.0001f)

        val fetch = RuntimeProgress(
            percent = 25,
            mirror = "mirrors.example",
            receivedBytes = 256,
            packagesDone = 3,
            packagesTotal = 12,
            stage = RuntimeStage.FETCH,
            totalBytes = 1024,
            bytesPerSecond = 65_536,
            attempt = 2,
            retryReason = "slow",
        )
        assertEquals(RuntimeStage.FETCH, fetch.stage)
        assertEquals(1024L, fetch.totalBytes)
        assertEquals(65_536L, fetch.bytesPerSecond)
        assertEquals(2, fetch.attempt)
        assertEquals("slow", fetch.retryReason)
        assertEquals(0.25f, fetch.fraction!!, 0.0001f)
        assertNull(RuntimeProgress(stage = RuntimeStage.PROBE).fraction)
    }

    @Test
    fun newChannelSetupStringsHaveMatchingPlaceholdersInBothLocales() {
        val en = File("src/main/res/values/strings_harness_settings.xml").readText()
        val zh = File("src/main/res/values-zh/strings_harness_settings.xml").readText()
        val names = listOf(
            "channel_setup_runtime_index",
            "channel_setup_runtime_probe",
            "channel_setup_runtime_fetch",
            "channel_setup_runtime_unpack",
            "channel_setup_runtime_verify",
            "channel_setup_switching",
            "channel_setup_reason_slow",
            "channel_setup_reason_stalled",
            "channel_setup_reason_network",
            "channel_setup_reason_integrity",
            "channel_setup_reason_signature",
            "channel_setup_reason_index",
            "channel_setup_reason_config",
            "channel_setup_reason_install",
            "channel_setup_reason_disk",
            "channel_setup_attempt",
            "channel_setup_download_percent",
            "channel_setup_downloaded_of",
            "channel_setup_rate",
            "channel_setup_low_speed",
        )
        fun value(xml: String, name: String): String? =
            Regex("""<string name="${Regex.escape(name)}"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
                .find(xml)?.groupValues?.get(1)
        fun placeholders(text: String): Set<String> =
            Regex("""%(\d+)\$[sd]""").findAll(text).map { it.groupValues[1] }.toSet()
        for (name in names) {
            val english = value(en, name)
            val chinese = value(zh, name)
            assertNotNull("missing English $name", english)
            assertNotNull("missing Chinese $name", chinese)
            assertEquals("placeholder mismatch for $name", placeholders(english!!), placeholders(chinese!!))
        }
    }
}
