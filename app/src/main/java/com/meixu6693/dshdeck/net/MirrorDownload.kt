package com.meixu6693.dshdeck.net

import com.meixu6693.dshdeck.cap.sandbox.receiveBytes
import com.meixu6693.dshdeck.core.net.DownloadMirror
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request

/** Each distinct pinned byte stream gets its own partial file, even for equivalent archives. */
internal object MirrorDownload {
    data class Target(val file: File, val pinnedSize: Long?)
    data class Progress(val host: String, val bytes: Long, val total: Long, val speed: Long)

    suspend fun rank(http: OkHttpClient, sources: List<String>, agent: String): List<String> {
        if (sources.size < 2) return sources
        return DownloadMirror.ranked(probe(http, sources, agent))
    }

    private const val SAMPLE = 128 * 1024
    private suspend fun probe(http: OkHttpClient, sources: List<String>, agent: String, offset: Long = 0) =
        DownloadMirror.probe(
            http.newBuilder().callTimeout(5, TimeUnit.SECONDS)
                .addInterceptor { chain ->
                    // A Wi-Fi-only proxy selector can reject SOCKS on redirects. Async calls need IOException.
                    try {
                        chain.proceed(chain.request())
                    } catch (failure: IllegalStateException) {
                        throw IOException("Probe route unavailable", failure)
                    }
                }.build(), sources, "",
            sampleBytes = if (offset == 0L) 256 * 1024 else SAMPLE,
            timeoutMs = 5500, userAgent = agent, quick = true, offset = offset,
        )

    suspend fun transfer(
        http: OkHttpClient, ordered: List<String>, agent: String,
        target: (String) -> Target, verify: (String) -> Unit,
        allowed: () -> Unit = {}, onCall: (Call) -> Unit = {}, progress: (Progress) -> Unit,
    ): String {
        val context = currentCoroutineContext()
        val attempts = ArrayDeque(ordered)
        if (target(ordered.first()).pinnedSize != null) attempts.addLast(ordered.first())
        // Only promote each alternative once. Keep the working route as a fallback.
        val promoted = mutableSetOf<String>()
        suspend fun fasterSource(url: String, current: Target, done: Long, rate: Long): String? {
            val size = current.pinnedSize ?: return null
            if (size - done < 4 * SAMPLE) return null
            val peers = ordered.filter { it != url && it !in promoted && target(it) == current }
            if (peers.isEmpty()) return null
            allowed()
            return probe(http, peers, agent, done)
                .filter { it.error == null && it.bytes == SAMPLE.toLong() && it.rate >= rate * 1.5 }
                .maxByOrNull { it.rate }?.mirror
        }

        val fast = http.newBuilder().readTimeout(15, TimeUnit.SECONDS).build()
        while (attempts.isNotEmpty()) {
            val url = attempts.removeFirst()
            context.ensureActive()
            allowed()
            val current = target(url)
            val (part, size) = current
            if ((size == null || part.length() >= size) && part.exists() && !part.delete()) {
                throw IOException("Cannot reset partial file")
            }
            val initial = part.length()
            val request = Request.Builder().url(url).header("User-Agent", agent)
                .header("Accept-Encoding", "identity")
                .apply { if (initial > 0) header("Range", "bytes=$initial-") }.build()
            val last = attempts.isEmpty()
            val call = (if (last) http else fast).newCall(request)
            onCall(call)
            context.ensureActive()
            val host = request.url.host
            progress(Progress(host, initial, size ?: -1, 0))
            try {
                call.execute().use { response ->
                    if (response.code == 416) part.delete()
                    if (response.code == 206 && size == null) throw IOException("Unsolicited range")
                    val body = response.body ?: throw IOException("Empty response")
                    val total = size ?: body.contentLength().takeIf { it >= 0 }
                    var windowBytes = if (response.code == 206) initial else 0L
                    var windowAt = System.nanoTime()
                    var nextProbe = windowAt
                    var reported = windowAt
                    var previous = windowBytes
                    progress(Progress(host, previous, total ?: -1, 0))
                    receiveBytes(part, total, response.code, response.header("Content-Range"), body.byteStream()) { done ->
                        context.ensureActive()
                        val now = System.nanoTime()
                        val elapsed = (now - windowAt) / 1_000_000
                        if (elapsed >= 15_000 && done != total) {
                            val rate = (done - windowBytes) * 1000 / elapsed
                            if (rate < 64 * 1024 && now >= nextProbe) {
                                if (size == null && !last) throw IOException("Slow mirror")
                                val better = fasterSource(url, current, done, rate)
                                if (better != null) {
                                    promoted.add(better)
                                    attempts.remove(better)
                                    attempts.addFirst(better)
                                    if (url !in attempts) attempts.addLast(url)
                                    throw IOException("Faster mirror available")
                                }
                                nextProbe = System.nanoTime() + TimeUnit.MINUTES.toNanos(1)
                            }
                            windowBytes = done
                            windowAt = System.nanoTime()
                        }
                        val interval = (now - reported) / 1_000_000
                        if (interval >= 1000 || done == total) {
                            progress(Progress(host, done, total ?: -1, (done - previous) * 1000 / interval.coerceAtLeast(1)))
                            reported = now
                            previous = done
                        }
                    }
                }
                context.ensureActive()
                try {
                    verify(url)
                } catch (e: Exception) {
                    part.delete()
                    throw e
                }
                context.ensureActive()
                return url
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                context.ensureActive()
                if (size == null) part.delete()
                if (attempts.isEmpty()) throw failure
            }
        }
        error("No download sources")
    }
}
