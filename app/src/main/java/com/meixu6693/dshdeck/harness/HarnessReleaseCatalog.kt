package com.meixu6693.dshdeck.harness

import android.content.Context
import android.net.Uri
import android.os.Build
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.about.DeckLinks
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

internal enum class HarnessChannel(val tag: String) { Latest("latest"), Alpha("alpha") }

@Serializable
internal data class HarnessRuntimeIdentity(val version: String, val payloadSha256: String)

@Serializable
internal data class ApprovedHarnessRelease(
    val channel: String,
    val runtimeVersion: String,
    val payloadSha256: String,
    val bundleUrl: String,
    val bundleSha256: String,
    val bundleBytes: Long,
    val apkVersionCode: Int,
    val apkSha256: String,
    val minSdk: Int,
    val abi: String,
    val freshInstall: Boolean = false,
    val compatibleFrom: List<HarnessRuntimeIdentity> = emptyList(),
) {
    val runtime: HarnessRuntimeIdentity get() = HarnessRuntimeIdentity(runtimeVersion, payloadSha256)

    fun allowsSource(source: HarnessRuntimeIdentity?): Boolean =
        if (source == null) freshInstall else source == runtime || source in compatibleFrom
}

@Serializable
private data class ReleaseCatalog(val schema: Int, val entries: List<ApprovedHarnessRelease>)

/** Only a release record signed alongside the production runtime key can approve a version transition. */
internal class HarnessReleaseCatalog(private val context: Context) {
    data class ChannelStatus(
        val compatibleReleases: List<ApprovedHarnessRelease>,
        val upgradeNeedsApk: ApprovedHarnessRelease?,
        val unverifiedTransition: Boolean,
    ) {
        val compatible: ApprovedHarnessRelease? get() = compatibleReleases.firstOrNull()
    }

    suspend fun channels(active: HarnessRuntimeIdentity?): Map<HarnessChannel, ChannelStatus> = withContext(Dispatchers.IO) {
        val installedApk = File(context.applicationInfo.sourceDir).inputStream().use { sha256(it) }
        val releases = load().filter { Build.VERSION.SDK_INT >= it.minSdk && it.abi in Build.SUPPORTED_ABIS }
        HarnessChannel.entries.associateWith { channel ->
            channelStatus(releases, channel, BuildConfig.VERSION_CODE, installedApk, active)
        }
    }

    /**
     * Download and install [release]. [onProgress] reports the bytes received and the expected
     * total while the bundle downloads; unpacking and the signature checks happen afterwards.
     */
    suspend fun install(
        release: ApprovedHarnessRelease,
        onProgress: (received: Long, total: Long) -> Unit = { _, _ -> },
    ) = withContext(Dispatchers.IO) {
        val tmp = File.createTempFile("approved-harness-", ".zip", context.cacheDir)
        try {
            val context = currentCoroutineContext()
            http.newCall(Request.Builder().url(release.bundleUrl).build()).execute().use { response ->
                check(response.isSuccessful)
                val body = checkNotNull(response.body)
                require(body.contentLength() == -1L || body.contentLength() == release.bundleBytes)
                val digest = MessageDigest.getInstance("SHA-256")
                var received = 0L
                body.byteStream().use { input ->
                    tmp.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            context.ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            received += count
                            require(received <= release.bundleBytes)
                            digest.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                            onProgress(received, release.bundleBytes)
                        }
                    }
                }
                require(received == release.bundleBytes && digest.digest().hex() == release.bundleSha256)
            }
            HarnessRuntime(this@HarnessReleaseCatalog.context).install(Uri.fromFile(tmp), release)
        } finally {
            tmp.delete()
        }
    }

    private fun load(): List<ApprovedHarnessRelease> {
        val archive = http.newCall(Request.Builder().url(CATALOG_URL).build()).execute().use { response ->
            if (response.code == 404) return emptyList()
            check(response.isSuccessful)
            checkNotNull(response.body).byteStream().use { it.readBounded(MAX_CATALOG_BYTES) }
        }
        return decodeArchive(archive, signingKey())
    }

    companion object {
        internal fun channelStatus(
            releases: List<ApprovedHarnessRelease>,
            channel: HarnessChannel,
            apkVersion: Int,
            apkDigest: String,
            active: HarnessRuntimeIdentity?,
        ): ChannelStatus {
            val sameChannel = releases.filter { it.channel == channel.tag }.sortedWith { left, right ->
                compareRuntimeVersions(right.runtimeVersion, left.runtimeVersion).takeIf { it != 0 }
                    ?: right.apkVersionCode.compareTo(left.apkVersionCode)
            }
            val exactApk = sameChannel.filter { it.apkVersionCode == apkVersion && it.apkSha256 == apkDigest }
            val compatible = exactApk.filter { it.allowsSource(active) }
            val bestAvailable = compatible.firstOrNull()
            val upgrade = sameChannel.firstOrNull { newer ->
                newer.apkVersionCode > apkVersion && newer.allowsSource(active) &&
                    (bestAvailable == null || (newer.runtime != bestAvailable.runtime &&
                        compareRuntimeVersions(newer.runtimeVersion, bestAvailable.runtimeVersion) >= 0))
            }
            return ChannelStatus(compatible, upgrade, compatible.isEmpty() && exactApk.isNotEmpty())
        }

        private fun compareRuntimeVersions(left: String, right: String): Int {
            val a = left.split('-', limit = 2)
            val b = right.split('-', limit = 2)
            for ((lhs, rhs) in a[0].split('.').zip(b[0].split('.'))) {
                lhs.toBigInteger().compareTo(rhs.toBigInteger()).let { if (it != 0) return it }
            }
            if (a.size == 1 || b.size == 1) return b.size.compareTo(a.size)
            val aPre = a[1].split('.')
            val bPre = b[1].split('.')
            for ((lhs, rhs) in aPre.zip(bPre)) {
                val aNumber = lhs.toBigIntegerOrNull()?.takeIf { lhs.all(Char::isDigit) }
                val bNumber = rhs.toBigIntegerOrNull()?.takeIf { rhs.all(Char::isDigit) }
                val order = when {
                    aNumber != null && bNumber != null -> aNumber.compareTo(bNumber)
                    aNumber != null -> -1
                    bNumber != null -> 1
                    else -> lhs.compareTo(rhs)
                }
                if (order != 0) return order
            }
            return aPre.size.compareTo(bPre.size)
        }

        internal fun decodeArchive(archive: ByteArray, key: PublicKey): List<ApprovedHarnessRelease> {
            require(archive.size <= MAX_CATALOG_BYTES)
            val manifest = ZipInputStream(ByteArrayInputStream(archive)).use { zip ->
                require(zip.nextEntry?.name == "catalog.json")
                val bytes = zip.readBounded(MAX_CATALOG_BYTES)
                require(zip.nextEntry?.name == "catalog.sig")
                val signed = zip.readBounded(384)
                require(signed.size == 384 && zip.nextEntry == null)
                val verifier = Signature.getInstance("SHA256withRSA").apply { initVerify(key) }
                verifier.update(bytes)
                require(verifier.verify(signed)) { "Harness release catalog signature did not match" }
                Json.decodeFromString<ReleaseCatalog>(bytes.decodeToString())
            }
            require(manifest.schema == 2 && manifest.entries.size <= 150)
            manifest.entries.forEach { entry ->
                require(HarnessChannel.entries.any { it.tag == entry.channel })
                require(VERSION.matches(entry.runtimeVersion) && HASH.matches(entry.payloadSha256))
                require(entry.compatibleFrom.all { VERSION.matches(it.version) && HASH.matches(it.payloadSha256) })
                require(HASH.matches(entry.bundleSha256) && HASH.matches(entry.apkSha256))
                require(entry.bundleBytes in 1..MAX_BUNDLE_BYTES && entry.apkVersionCode > 0 && entry.minSdk >= 26)
                val url = entry.bundleUrl.toHttpUrl()
                require(url.isHttps && url.host == "github.com" && url.port == 443 && url.username.isEmpty() && url.password.isEmpty())
                require(url.encodedPath.startsWith("/MeiXu6693/dsh-deck/releases/download/") && url.encodedPath.endsWith(".zip"))
                require(url.encodedQuery == null && url.encodedFragment == null)
            }
            return manifest.entries
        }

        private const val CATALOG_URL = "${DeckLinks.HARNESS_REPO}/releases/download/harness-catalog/harness-catalog.zip"
        private const val MAX_CATALOG_BYTES = 512 * 1024
        private const val MAX_BUNDLE_BYTES = 260L * 1024 * 1024
        private val HASH = Regex("[0-9a-f]{64}")
        private val VERSION = Regex("[0-9]+\\.[0-9]+\\.[0-9]+(?:-[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)*)?")
        private val http by lazy { OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(40, TimeUnit.SECONDS).build() }
    }
}

internal fun signingKey() = KeyFactory.getInstance("RSA").generatePublic(
    X509EncodedKeySpec(Base64.getDecoder().decode(BuildConfig.HARNESS_RUNTIME_PUBLIC_KEY)),
)

private fun sha256(input: InputStream): String {
    val hash = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) return hash.digest().hex()
        hash.update(buffer, 0, count)
    }
}

private fun InputStream.readBounded(maximum: Int): ByteArray {
    val buffer = ByteArray(8192)
    val output = ByteArrayOutputStream()
    while (true) {
        val count = read(buffer)
        if (count < 0) return output.toByteArray()
        require(output.size() + count <= maximum)
        output.write(buffer, 0, count)
    }
}

private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
