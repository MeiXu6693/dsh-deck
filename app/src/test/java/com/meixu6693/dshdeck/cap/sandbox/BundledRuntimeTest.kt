package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.BuildConfig
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class BundledRuntimeTest {
    @Test fun generatedBuildInputsMatchTheVerifiedRecipe() {
        assertEquals("janux/closure.json", BundledRuntime.ASSET)
        assertEquals("r", BundledRuntime.STORE_NAME)
        assertEquals("libjanux.so", BundledRuntime.LIBRARY)
        val engine = File(requireNotNull(System.getProperty("deck.januxInput")))
        assertEquals(BundledRuntime.ENGINE_BYTES, engine.length())
        val hash = MessageDigest.getInstance("SHA-256").digest(engine.readBytes())
        assertEquals(BundledRuntime.ENGINE_SHA256, hash.joinToString("") { "%02x".format(it) })
        val closure = File("src/janux/assets", BundledRuntime.ASSET).readText()
        assertTrue(closure.contains("nodejs-slim-" + BundledRuntime.NODE_DIST_VERSION))
        val lock = File("../tools/harness/package-lock.json")
        val actual = MessageDigest.getInstance("SHA-256").digest(lock.readBytes())
        assertEquals(BuildConfig.INSTALL_LOCK_SHA, actual.joinToString("") { "%02x".format(it) })
        assertNotNull(BundledRuntime.forAbis(listOf(BundledRuntime.ABI)))
        assertNull(BundledRuntime.forAbis(listOf("x86_64")))
    }

    @Test fun onlyVerifiedArchivesOfTheCurrentGenerationAreReady() {
        with(BundledRuntime) {
            val root = java.nio.file.Files.createTempDirectory("runtime-marker").toFile()
            try {
                File(root, STORE_NAME).mkdirs()
                val marker = File(root, "runtime-installed.json")
                fun write(version: String = VERSION, hash: String = SHA256, lib: String = ENGINE_SHA256) {
                    marker.writeText("""{"backend":"janux","version":"$version","sha256":"$hash","libjanuxSha256":"$lib","installedAt":123}""")
                }
                assertNull(generation(root))
                write()
                assertEquals("$SHA256-123", generation(root))
                val original = marker.readText()
                marker.writeText(original.replace("\"backend\":\"janux\",", ""))
                assertNull(generation(root))
                marker.writeText(original.replace("\"janux\"", "\"other\""))
                assertNull(generation(root))
                marker.writeText(original.replace(":123}", ":0}"))
                assertNull(generation(root))
                write(version = "older")
                assertNull(generation(root))
                write(hash = "0".repeat(64))
                assertNull(generation(root))
                write(lib = "unexpected")
                assertNull(generation(root))
                write()
                val valid = marker.readText()
                for (invalid in listOf(
                    valid.replace("123}", "0}"),
                    valid.replace("123}", "\"123\"}"),
                    valid.replace("installedAt", "missing"),
                    valid.replace(SHA256, "not-a-digest"),
                    valid.replace(VERSION, ""),
                )) {
                    marker.writeText(invalid)
                    assertNull(compatibleReceipt(root))
                    assertNull(generation(root))
                }
                marker.writeText("{")
                assertNull(generation(root))
            } finally { root.deleteRecursively() }
        }
    }

    @Test
    fun runtimeProgressDistinguishesIndeterminateAndMeasuredStages() {
        val progress = RuntimeProgress(percent = 25)
        assertNull(progress.stage)
        assertNull(progress.totalBytes)
        assertNull(progress.bytesPerSecond)
        assertNull(progress.attempt)
        assertNull(progress.retryReason)
        assertEquals(0.25f, progress.fraction!!, 0.0001f)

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
        assertNull(RuntimeProgress(stage = RuntimeStage.INDEX).fraction)
    }
}
