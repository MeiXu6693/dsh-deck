package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.BuildConfig
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class BundledRuntimeTest {
    private val recipe = RuntimeRecipe.parse(File("src/main/assets", BundledRuntime.ASSET).readText())

    @Test fun generatedBuildInputsMatchTheVerifiedRecipe() {
        assertEquals(recipe.upstream.sha256, GuestImage.Debian.sha256)
        assertEquals(recipe.upstream.bytes, GuestImage.Debian.bytes)
        val selected = if (BuildConfig.GUEST_BACKEND == "janux") GuestImage.AlpineNix else GuestImage.Debian
        assertEquals(selected.sha256, BundledRuntime.SHA256)
        assertEquals(selected.bytes, BundledRuntime.BYTES)
        assertEquals(selected.nameOnDisk, BundledRuntime.STORE_NAME)
        assertEquals(recipe.nodeDist.version, BundledRuntime.NODE_DIST_VERSION)
        val lock = File("../tools/harness/package-lock.json")
        val actual = MessageDigest.getInstance("SHA-256").digest(lock.readBytes())
        assertEquals(BuildConfig.INSTALL_LOCK_SHA, actual.joinToString("") { "%02x".format(it) })
        assertNotNull(BundledRuntime.forAbis(listOf(BundledRuntime.ABI)))
        assertNull(BundledRuntime.forAbis(listOf("x86_64")))
    }

    @Test fun legacyAppineRequiresItsOwnRealStoreAndVerifiedReceiptEvenInJanuxBuilds() {
        val root = java.nio.file.Files.createTempDirectory("legacy-appine").toFile()
        val engine = GuestBackend.Appine
        val receipt = RuntimeReceipt(engine)
        val store = File(root, engine.storeName)
        val marker = File(root, "runtime-installed.json")
        val sha = BuildConfig.ROOTFS_SHA
        val legacy = """{"version":"${engine.image.version}","sha256":"$sha","libappineSha256":"${BuildConfig.APPINE_SHA}","installedAt":1}"""
        try {
            assertNull(receipt.generation(root))
            marker.writeText(legacy)
            assertNull(receipt.generation(root))
            store.mkdir()
            assertEquals("$sha-1", receipt.generation(root))
            assertEquals(BuildConfig.APPINE_BYTES, receipt.engineBytes)
            marker.writeText(legacy.replace("{", """{"backend":"appine","""))
            assertEquals("$sha-1", receipt.generation(root))
            marker.writeText(legacy.replace("{", """{"backend":"janux","""))
            assertNull(receipt.generation(root))
            marker.writeText(legacy.replace(BuildConfig.APPINE_SHA, "0".repeat(64)))
            assertNull(receipt.generation(root))
            marker.delete()
            assertNull(receipt.generation(root))
            marker.writeText(legacy)
            store.delete()
            java.nio.file.Files.createSymbolicLink(store.toPath(), root.toPath())
            try { assertNull(receipt.generation(root)) } finally { java.nio.file.Files.delete(store.toPath()) }
        } finally { root.deleteRecursively() }
    }

    @Test fun onlyVerifiedArchivesOfTheCurrentGenerationAreReady() {
        with(BundledRuntime) {
            val root = java.nio.file.Files.createTempDirectory("runtime-marker").toFile()
            try {
                File(root, STORE_NAME).mkdirs()
                val marker = File(root, "runtime-installed.json")
                fun write(version: String = VERSION, hash: String = SHA256, lib: String = ENGINE_SHA256) {
                    marker.writeText("""{"backend":"${backend.id}","version":"$version","sha256":"$hash","${backend.digestKey}":"$lib","installedAt":123}""")
                }
                assertNull(generation(root))
                write()
                assertEquals("$SHA256-123", generation(root))
                for (url in recipe.rootfsUrls) {
                    val hash = recipe.rootfsArchive(url).sha256
                    write(hash = hash)
                    if (backend == GuestBackend.Appine) assertEquals("$hash-123", generation(root))
                    else assertNull(generation(root))
                }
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
        assertNull(RuntimeProgress(stage = RuntimeStage.PROBE).fraction)
    }
}
