package com.meixu6693.dshdeck.harness

import java.io.ByteArrayOutputStream
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HarnessReleaseCatalogTest {
    private val artifact = "a".repeat(64)
    private val sourcePayload = "b".repeat(64)
    private val source = "0.2.3-alpha.2"
    private val stable = "0.2.2-rc.5"
    private val document = """
        {"schema":2,"entries":[{"channel":"latest","runtimeVersion":"$stable","payloadSha256":"$artifact",
        "bundleUrl":"https://github.com/MeiXu6693/Deck/releases/download/candidate/runtime.zip",
        "bundleSha256":"$artifact","bundleBytes":1024,"apkVersionCode":53,"apkSha256":"$artifact",
        "minSdk":37,"abi":"arm64-v8a","freshInstall":true,
        "compatibleFrom":[{"version":"$source","payloadSha256":"$sourcePayload"}]}]}
    """.trimIndent()

    @Test fun signedReleaseAllowsOnlyRecordedVersionTransitions() {
        val release = HarnessReleaseCatalog.decodeArchive(bundle(document), key.public).single()
        assertEquals(stable, release.runtimeVersion)
        assertEquals(37, release.minSdk)
        assertTrue(release.allowsSource(null))
        assertTrue(release.allowsSource(HarnessRuntimeIdentity(source, sourcePayload)))
        assertTrue(release.allowsSource(HarnessRuntimeIdentity(stable, artifact)))
        assertFalse(release.allowsSource(HarnessRuntimeIdentity(source, artifact)))
        assertFalse(release.allowsSource(HarnessRuntimeIdentity(stable, sourcePayload)))
    }

    @Test fun alteredMetadataOrAnotherRepositoryIsRejected() {
        val modified = document.replace("1024", "2048")
        assertThrows(IllegalArgumentException::class.java) {
            HarnessReleaseCatalog.decodeArchive(bundle(document, modified), key.public)
        }
        val foreign = document.replace("/MeiXu6693/Deck/", "/other/repo/")
        assertThrows(IllegalArgumentException::class.java) {
            HarnessReleaseCatalog.decodeArchive(bundle(foreign), key.public)
        }
    }

    @Test fun newerHarnessOnNewerApkIsVisibleAlongsideTheInstalledRuntime() {
        val installed = HarnessReleaseCatalog.decodeArchive(bundle(document), key.public).single()
        val old = installed.copy(runtimeVersion = "0.2.2-rc.1", compatibleFrom = listOf(installed.runtime))
        val next = installed.copy(runtimeVersion = "0.2.2-rc.10", payloadSha256 = sourcePayload,
            apkVersionCode = 54, compatibleFrom = listOf(installed.runtime))
        val options = HarnessReleaseCatalog.channelStatus(
            listOf(old, next.copy(runtimeVersion = "0.2.2-rc.9"), installed, next),
            HarnessChannel.Latest, installed.apkVersionCode, installed.apkSha256, installed.runtime,
        )
        assertEquals(installed, options.compatible)
        assertEquals(next, options.upgradeNeedsApk)
    }

    private fun bundle(signed: String, shipped: String = signed): ByteArray {
        val signature = Signature.getInstance("SHA256withRSA").apply {
            initSign(key.private)
            update(signed.toByteArray())
        }.sign()
        return ByteArrayOutputStream().also { archive ->
            ZipOutputStream(archive).use { zip ->
                for ((name, bytes) in listOf("catalog.json" to shipped.toByteArray(), "catalog.sig" to signature)) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
        }.toByteArray()
    }

    private companion object {
        val key by lazy { KeyPairGenerator.getInstance("RSA").apply { initialize(3072) }.generateKeyPair() }
    }
}
