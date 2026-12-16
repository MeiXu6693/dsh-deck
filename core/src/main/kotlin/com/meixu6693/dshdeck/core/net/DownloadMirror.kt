package com.meixu6693.dshdeck.core.net

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

data class MirrorProbe(
    val mirror: String,
    val bytes: Long,
    val millis: Long,
    val code: Int = 0,
    val error: String? = null,
) {
    val rate: Double get() = bytes * 1000.0 / maxOf(millis, 1L)
}

/**
 * Mirror endpoints shared by the app and the guest runtime.
 *
 * Guest processes get [environment] from AppineEnvironment; the runtime installer
 * also writes [shellExports] to /etc/profile.d so tools started from a shell see
 * the same mirrors. Add new tool mirror variables here and both paths pick them up.
 */
object DownloadMirror {
    const val NPM_OFFICIAL = "https://registry.npmjs.org"
    const val NPM_MIRROR = "https://registry.npmmirror.com"
    val NPM_REGISTRIES: List<String> = listOf(NPM_MIRROR, NPM_OFFICIAL)

    /** Environment for npm/pnpm and later guest-side downloaders. */
    val environment: Map<String, String> = mapOf(
        "npm_config_registry" to NPM_MIRROR,
    )

    fun shellExports(): String = buildString {
        appendLine("# Generated during Deck runtime installation.")
        for ((name, value) in environment) {
            appendLine("export $name='${value.replace("'", "'\\''")}'")
        }
    }

    /**
     * Measure each mirror in parallel: read up to [sampleBytes] within the client's
     * call timeout, so a slow mirror is ranked by what it actually delivers in that
     * window instead of a short initial burst. A 256 KiB sample sat on cache/first
     * burst and picked slow mirrors; 1 MiB plus the 5 s budget separates them.
     */
    suspend fun probe(
        client: OkHttpClient,
        mirrors: List<String>,
        path: String,
        sampleBytes: Int = 1024 * 1024,
        timeoutMs: Long = 7_000,
        userAgent: String,
    ): List<MirrorProbe> = coroutineScope {
        mirrors.map { mirror ->
            async(Dispatchers.IO) {
                // withTimeoutOrNull guarantees the install never hangs in a blocked
                // DNS/connect; cancelling calls call.cancel() through enqueue.
                withTimeoutOrNull(timeoutMs) {
                    probeOne(client, mirror, path, sampleBytes, userAgent)
                } ?: MirrorProbe(mirror, 0, timeoutMs, 0, "probe timeout")
            }
        }.awaitAll()
    }

    private suspend fun probeOne(
        client: OkHttpClient,
        mirror: String,
        path: String,
        sampleBytes: Int,
        userAgent: String,
    ): MirrorProbe = suspendCancellableCoroutine { continuation ->
        val started = System.nanoTime()
        var bytes = 0L
        fun elapsed(): Long = maxOf(1L, (System.nanoTime() - started) / 1_000_000)
        fun finish(probe: MirrorProbe) {
            if (continuation.isActive) runCatching { continuation.resumeWith(Result.success(probe)) }
        }
        val request = Request.Builder()
            .url("$mirror/$path")
            .header("User-Agent", userAgent)
            .header("Accept-Encoding", "identity")
            .header("Range", "bytes=0-${sampleBytes - 1}")
            .build()
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                finish(MirrorProbe(mirror, bytes, elapsed(), 0, e.javaClass.simpleName))
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { r ->
                    val code = r.code
                    if (code == 200 || code == 206) {
                        try {
                            r.body?.byteStream()?.use { input ->
                                val buffer = ByteArray(64 * 1024)
                                while (bytes < sampleBytes) {
                                    val want = minOf(buffer.size.toLong(), sampleBytes - bytes).toInt()
                                    val n = input.read(buffer, 0, want)
                                    if (n < 0) break
                                    bytes += n
                                }
                            }
                            finish(MirrorProbe(mirror, bytes, elapsed(), code, null))
                        } catch (e: IOException) {
                            finish(MirrorProbe(mirror, bytes, elapsed(), code, e.javaClass.simpleName))
                        }
                    } else {
                        finish(MirrorProbe(mirror, 0, elapsed(), code, "http $code"))
                    }
                }
            }
        })
    }

    fun ranked(probes: List<MirrorProbe>): List<String> =
        probes.sortedWith(
            compareByDescending<MirrorProbe> { it.bytes > 0 }.thenByDescending { it.rate },
        ).map { it.mirror }
}
