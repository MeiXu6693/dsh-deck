package com.meixu6693.dshdeck.cap.sandbox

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
    fun assetsMatchManifests() {
        val toolManifest = Json.parseToJsonElement(File("../tools/appine/manifest.json").readText()).jsonObject
        val assetManifest = Json.parseToJsonElement(File("src/main/assets/appine/MANIFEST.json").readText()).jsonObject
        assertEquals("arm64-v8a", toolManifest.getValue("abi").jsonPrimitive.content)
        assertEquals(BundledRuntime.NODE_VERSION, toolManifest.getValue("node").jsonPrimitive.content)
        assertEquals("npm-on-first-choice", toolManifest.getValue("dshInstall").jsonPrimitive.content)
        assertFalse("dsh" in toolManifest || "dsh" in assetManifest)
        assertEquals(BundledRuntime.ASSET, assetManifest.getValue("rootfs").jsonObject.getValue("asset").jsonPrimitive.content)
        assertEquals(BundledRuntime.SHA256, assetManifest.getValue("rootfs").jsonObject.getValue("sha256").jsonPrimitive.content)
        val rootfs = File("src/main/assets/${BundledRuntime.ASSET}")
        val lib = File("src/main/jniLibs/arm64-v8a/libappine.so")
        assertEquals(BundledRuntime.BYTES, rootfs.length())
        assertEquals(BundledRuntime.BYTES, toolManifest.getValue("assets").jsonObject.getValue("rootfs").jsonObject.getValue("bytes").jsonPrimitive.content.toLong())
        assertEquals(BundledRuntime.SHA256, sha(rootfs))
        assertEquals(BundledRuntime.LIBAPPINE_BYTES, lib.length())
        assertEquals(BundledRuntime.LIBAPPINE_SHA256, sha(lib))
    }

    @Test
    fun imageContainsNodeWithoutNpmPackages() {
        val file = File("src/main/assets/" + BundledRuntime.ASSET)
        val names = mutableSetOf<String>()
        java.util.zip.GZIPInputStream(file.inputStream().buffered()).use { gz ->
            org.apache.commons.compress.archivers.tar.TarArchiveInputStream(gz).use { tar ->
                while (true) {
                    val entry = tar.nextEntry ?: break
                    val name = entry.name.removePrefix("./").trimEnd('/')
                    assertFalse(name, name == "opt/dsh" || name.startsWith("opt/dsh/") ||
                        "node_modules" in name.split("/") || name.startsWith("opt/npm") || name.startsWith("opt/deck-bridge") || name.endsWith("/koffi.node"))
                    names.add(name)
                }
            }
        }
        assertTrue(names.containsAll(listOf("usr/bin/node", "bin/tar", "etc/target")))
    }

    @Test
    fun oldRuntimeAssetsAreGone() {
        for (path in listOf(
            "src/main/assets/runtime/rootfs.tar.xz",
            "src/main/assets/runtime/rootfs-x86_64.tar.xz",
            "src/main/assets/harness/android/pty.node",
            "src/main/jniLibs/arm64-v8a/libnodebionic.so",
            "src/main/jniLibs/arm64-v8a/libproot.so",
            "src/main/jniLibs/arm64-v8a/libabwrap.so",
        )) assertFalse(path, File(path).exists())
        assertTrue(File("src/main/jniLibs/arm64-v8a/libappine.so").isFile)
        assertTrue(File("src/main/assets/appine/rootfs.tgz").isFile)
        assertFalse(File("src/main/assets/harness/pnpm.zip").exists())
    }

    @Test
    fun rootfsManifestSizesMatchRecord() {
        val manifest = Json.parseToJsonElement(File("../tools/appine/manifest.json").readText()).jsonObject
        val rootfs = manifest.getValue("assets").jsonObject.getValue("rootfs").jsonObject
        assertEquals(BundledRuntime.BYTES, rootfs.getValue("bytes").jsonPrimitive.content.toLong())
        assertEquals(BundledRuntime.FILE_BYTES, rootfs.getValue("unpackedBytes").jsonPrimitive.content.toLong())
        assertEquals(BundledRuntime.ENTRIES, rootfs.getValue("entries").jsonPrimitive.content.toInt())
        val lib = manifest.getValue("assets").jsonObject.getValue("libappine").jsonObject
        assertEquals(BundledRuntime.LIBAPPINE_SHA256, lib.getValue("sha256").jsonPrimitive.content)
    }
}
