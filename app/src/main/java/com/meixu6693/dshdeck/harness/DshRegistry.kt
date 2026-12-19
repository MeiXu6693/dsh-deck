package com.meixu6693.dshdeck.harness

import android.content.Context
import android.util.Log
import com.meixu6693.dshdeck.core.net.DownloadMirror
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

/** Android HTTP transport only. The caller owns the Appine store and activation. */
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
            check(response.isSuccessful) { "npm CLI download failed (HTTP " + response.code + ")" }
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
            check(MessageDigest.isEqual(MessageDigest.getInstance("SHA-512").digest(archive),
                Base64.getDecoder().decode(DshInstall.NPM_SHA512))) { "npm CLI checksum mismatch" }
            archive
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
