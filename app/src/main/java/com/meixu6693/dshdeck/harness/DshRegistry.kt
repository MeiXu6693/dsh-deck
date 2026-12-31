package com.meixu6693.dshdeck.harness

import android.content.Context
import android.util.Log
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.core.net.DownloadMirror
import com.meixu6693.dshdeck.about.AppUpdateChannelRule
import com.meixu6693.dshdeck.about.MirrorRoute
import com.meixu6693.dshdeck.core.net.NetProxy
import com.meixu6693.dshdeck.settings.NetProxyStore
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

internal data class NpmBootstrap(val archive: ByteArray, val registries: List<String>)

/** Android HTTP transport only. The caller owns the Janux store and activation. */
internal class DshRegistry(private val context: Context) {
    suspend fun resolveVersion(channel: HarnessChannel): String = resolveTaggedVersion(PACKUMENT, channel.tag)

    private suspend fun resolveTaggedVersion(packument: String, tag: String): String = withContext(Dispatchers.IO) {
        MirrorRoute.first(MirrorRoute.candidates(packument, policy = MirrorRoute.Policy.Npm)) { url ->
            openSmall(url).use { response ->
                check(response.isSuccessful) { "npm registry HTTP " + response.code }
                val body = checkNotNull(response.body).string()
                val version = JSONObject(body).getJSONObject("dist-tags").getString(tag)
                check(DshInstall.version.matches(version)) { "Invalid npm dist-tag version" }
                android.util.Log.i(TAG, "npm metadata source=${response.request.url.host}, version=$version")
                version
            }
        }
    }

    suspend fun prepareNpm(): NpmBootstrap {
        val start = System.nanoTime()
        val probes = DownloadMirror.probe(
            client().newBuilder().followSslRedirects(false).callTimeout(4, TimeUnit.SECONDS).build(),
            MirrorRoute.npmRegistries(), DshInstall.NPM_PATH.removePrefix("/"),
            sampleBytes = 128 * 1024, timeoutMs = 4000, userAgent = "Deck", quick = true, gzip = true,
        )
        val order = DownloadMirror.ranked(probes)
        for (probe in probes) {
            Log.i(TAG, "npm probe host=${java.net.URI(probe.mirror).host} bytes=${probe.bytes} ms=${probe.millis} code=${probe.code}")
        }
        return MirrorRoute.first(order) { registry ->
            val archive = npmArchive(registry)
            Log.i(TAG, "npm cli host=${java.net.URI(registry).host} bytes=${archive.size} elapsedMs=${(System.nanoTime() - start) / 1_000_000}")
            NpmBootstrap(archive, listOf(registry) + (order - registry))
        }
    }

    /** Retrieve the pinned npm CLI only after selection. Never trust an unverified archive. */
    private suspend fun npmArchive(registry: String): ByteArray =
        openSmall(registry + DshInstall.NPM_PATH).use { response ->
            if (!response.isSuccessful) throw RuntimeInstallFailure(R.string.channel_setup_download_failed)
            val bytes = java.io.ByteArrayOutputStream()
            checkNotNull(response.body).byteStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    check(bytes.size() + n <= 12 * 1024 * 1024) { "npm CLI exceeds size limit" }
                    bytes.write(buf, 0, n)
                }
            }
            val archive = bytes.toByteArray()
            if (!MessageDigest.isEqual(MessageDigest.getInstance("SHA-512").digest(archive),
                Base64.getDecoder().decode(DshInstall.NPM_SHA512))) {
                throw RuntimeInstallFailure(R.string.channel_setup_integrity)
            }
            archive
        }


    fun dshIntegrity(version: String): String {
        require(DshInstall.version.matches(version))
        return openSmall("$PACKUMENT/$version").use { response ->
            check(response.isSuccessful) { "读取 DSH 版本摘要失败，HTTP " + response.code }
            val source = checkNotNull(response.body).source()
            check(!source.request(1024L * 1024 + 1))
            val pkg = JSONObject(source.readByteArray().decodeToString())
            check(pkg.getString("name") == "@deepseek-ai/dsh" && pkg.getString("version") == version)
            pkg.getJSONObject("dist").getString("integrity").also { check(it.startsWith("sha512-")) }
        }
    }

    /** Resolve the app channel at first install, independently of the DSH channel. */
    fun initialBundle(): DshInstall.Bundle {
        val dev = context.packageName == AppUpdateChannelRule.DEV_PACKAGE || context.packageName == "com.meixu6693.dshdeck.jx"
        val tag = if (dev) "dev" else "latest"
        val name = DshInstall.BUNDLE_NAME
        val base = MirrorRoute.NPM_OFFICIAL + "/" + name
        return openSmall("$base/$tag").use { response ->
            if (!response.isSuccessful) throw RuntimeInstallFailure(R.string.channel_setup_bundle)
            val source = checkNotNull(response.body).source()
            check(!source.request(512L * 1024 + 1))
            val pkg = JSONObject(source.readByteArray().decodeToString())
            val release = pkg.getString("version")
            val dist = pkg.getJSONObject("dist")
            check(pkg.getString("name") == name && dist.getString("tarball") == "$base/-/$name-$release.tgz")
            check(if (dev) AppUpdateChannelRule.isDevVersion(release)
                else DshInstall.version.matches(release) && '-' !in release) { "Android Use 版本与通道不符" }
            val deps = pkg.getJSONObject("dependencies")
            DshInstall.Bundle(release, dist.getString("integrity"),
                mapOf(DshInstall.CUA_PROVIDER to deps.getString(DshInstall.CUA_PROVIDER)))
        }
    }

    data class Artifact(val digest: String, val bytes: ByteArray)

    /** Read only the exact public npm artifact. Never follow a tarball URL from plugin code. */
    fun bridgeArtifact(version: String): Artifact {
        require(DshInstall.version.matches(version))
        val base = MirrorRoute.NPM_OFFICIAL + "/dsh-deck-bridge"
        fun read(url: String, limit: Long): ByteArray = openSmall(url).use { response ->
            check(response.isSuccessful) { "读取组合包失败，HTTP " + response.code }
            val source = checkNotNull(response.body).source()
            check(!source.request(limit + 1)) { "组合包超过检查大小限制" }
            source.readByteArray()
        }
        val metadata = JSONObject(read("$base/$version", 512L * 1024).decodeToString())
        check(metadata.getString("name") == "dsh-deck-bridge" && metadata.getString("version") == version)
        val dist = metadata.getJSONObject("dist")
        val url = "$base/-/dsh-deck-bridge-$version.tgz"
        check(dist.getString("tarball") == url) { "无法确认组合包来源" }
        val bytes = read(url, 4L * 1024 * 1024)
        val digest = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-512").digest(bytes))
        check(dist.getString("integrity") == "sha512-$digest") { "组合包完整性校验失败" }
        return Artifact(digest, bytes)
    }

    private val configuredHttp by lazy { NetProxy.shared.client(http.newBuilder()) }

    private fun client() = if (NetProxyStore.get(context).get().isBlank()) http else configuredHttp

    private fun openSmall(url: String): okhttp3.Response {
        val request = Request.Builder().url(url).build()
        return client().newCall(request).execute()
    }

    private companion object {
        const val PACKUMENT = MirrorRoute.NPM_OFFICIAL + "/@deepseek-ai%2Fdsh"
        const val TAG = "DeckNpmRuntime"
        val http by lazy {
            OkHttpClient.Builder()
                .followSslRedirects(false)
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .build()
        }
    }
}
