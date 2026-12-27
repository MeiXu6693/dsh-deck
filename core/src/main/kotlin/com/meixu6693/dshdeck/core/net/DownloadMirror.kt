package com.meixu6693.dshdeck.core.net

import java.io.IOException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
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
 * npm mirrors are installer-only. Nix mirrors also serve signed store paths
 * in Janux. They never supply a flake registry or change a project's inputs.
 */
object DownloadMirror {
    const val NIX_OFFICIAL = "https://cache.nixos.org"
    val NIX_STORES = listOf(
        "https://mirrors.tuna.tsinghua.edu.cn/nix-channels/store",
        "https://mirrors.ustc.edu.cn/nix-channels/store",
        NIX_OFFICIAL,
    )

    // Keep Nix's configured substituters (including the official fallback) and
    // its signing keys. Cache servers normally advertise the same priority.
    val nixExtraStores = NIX_STORES.filterNot { it == NIX_OFFICIAL }
        .mapIndexed { index, url -> "$url?priority=" + (index + 1) * 10 }.joinToString(" ")

    const val NPM_OFFICIAL = "https://registry.npmjs.org"
    const val NPM_MIRROR = "https://registry.npmmirror.com"
    val NPM_REGISTRIES: List<String> = listOf(NPM_MIRROR, NPM_OFFICIAL)

    /** Stop after two good samples or a short grace after the first. Keep all fallback URLs. */
    suspend fun <T, R : Any> collect(
        inputs: List<T>,
        enough: (R) -> Boolean,
        skipped: (T) -> R,
        read: suspend (T) -> R,
    ): List<R> = coroutineScope {
        val queue = Channel<Pair<Int, R>>(inputs.size)
        val results = MutableList<R?>(inputs.size) { null }
        val jobs = inputs.mapIndexed { index, input ->
            launch { queue.send(index to read(input)) }
        }
        suspend fun receiveGood(): Boolean {
            while (true) {
                if (results.all { it != null }) return false
                val (index, result) = queue.receive()
                results[index] = result
                if (enough(result)) return true
            }
        }
        try {
            if (receiveGood()) withTimeoutOrNull(450L) { receiveGood() }
        } finally {
            jobs.forEach { it.cancel() }
        }
        inputs.mapIndexed { index, input -> results[index] ?: skipped(input) }
    }

    suspend fun probe(
        client: OkHttpClient,
        mirrors: List<String>,
        path: String,
        sampleBytes: Int = 1024 * 1024,
        timeoutMs: Long = 7_000,
        userAgent: String,
        quick: Boolean = false,
        gzip: Boolean = false,
        offset: Long = 0,
        expectedSize: Long? = null,
    ): List<MirrorProbe> = collect(
        mirrors,
        enough = { it: MirrorProbe -> quick && it.error == null && it.bytes == sampleBytes.toLong() },
        skipped = { MirrorProbe(it, 0, 0, error = "cancelled after selection") },
    ) { mirror ->
        withTimeoutOrNull(timeoutMs) {
            probeOne(client, mirror, path, sampleBytes, userAgent, gzip, offset, expectedSize)
        } ?: MirrorProbe(mirror, 0, timeoutMs, 0, "probe timeout")
    }

    private suspend fun probeOne(
        client: OkHttpClient,
        mirror: String,
        path: String,
        sampleBytes: Int,
        userAgent: String,
        gzip: Boolean,
        offset: Long,
        expectedSize: Long?,
    ): MirrorProbe = suspendCancellableCoroutine { continuation ->
        val started = System.nanoTime()
        var bytes = 0L
        fun elapsed(): Long = maxOf(1L, (System.nanoTime() - started) / 1_000_000)
        fun finish(probe: MirrorProbe) {
            if (continuation.isActive) runCatching { continuation.resumeWith(Result.success(probe)) }
        }
        val request = Request.Builder()
            // A pinned blob and a tarball can have different paths for identical bytes.
            .url(if (path.isEmpty()) mirror else "$mirror/$path")
            .header("User-Agent", userAgent)
            .header("Accept-Encoding", "identity")
            .header("Range", "bytes=$offset-${offset + sampleBytes - 1}")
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
                    val prefix = "bytes $offset-${offset + sampleBytes - 1}/"
                    val range = r.header("Content-Range")
                    val valid = when {
                        expectedSize != null && code == 206 -> range == prefix + expectedSize
                        offset > 0 -> code == 206 && range?.startsWith(prefix) == true
                        expectedSize != null && code == 200 -> r.body?.contentLength() == expectedSize
                        else -> true
                    }
                    if (!valid) {
                        finish(MirrorProbe(mirror, 0, elapsed(), code, "range unavailable"))
                        return
                    }
                    if (code == 200 || code == 206) {
                        try {
                            if (gzip && r.body?.source()?.rangeEquals(0, okio.ByteString.of(31, -117, 8)) != true) {
                                finish(MirrorProbe(mirror, 0, elapsed(), code, "invalid gzip"))
                                return
                            }
                            r.body?.byteStream()?.use { input ->
                                val buffer = ByteArray(64 * 1024)
                                while (bytes < sampleBytes) {
                                    val want = minOf(buffer.size.toLong(), sampleBytes - bytes).toInt()
                                    val n = input.read(buffer, 0, want)
                                    if (n < 0) break
                                    bytes += n
                                }
                            }
                            val error = if (expectedSize != null && bytes < sampleBytes) "short sample" else null
                            finish(MirrorProbe(mirror, bytes, elapsed(), code, error))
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
            compareByDescending<MirrorProbe> { it.error == null && it.bytes > 0 }.thenByDescending { it.rate },
        ).map { it.mirror }
}
