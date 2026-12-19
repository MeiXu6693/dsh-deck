package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
