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
        val probes = DownloadMirror.probe(
            http.newBuilder().callTimeout(5, TimeUnit.SECONDS)
                .addInterceptor { chain ->
                    // A Wi-Fi-only proxy selector can reject SOCKS on redirects. Async calls need IOException.
                    try {
                        chain.proceed(chain.request())
                    } catch (failure: IllegalStateException) {
                        throw IOException("Probe route unavailable", failure)
                    }
                }.build(), sources, "",
            sampleBytes = 256 * 1024, timeoutMs = 5500, userAgent = agent, quick = true,
        )
        return DownloadMirror.ranked(probes)
    }

    suspend fun transfer(
        http: OkHttpClient, ordered: List<String>, agent: String,
        target: (String) -> Target, verify: (String) -> Unit,
        allowed: () -> Unit = {}, onCall: (Call) -> Unit = {}, progress: (Progress) -> Unit,
    ): String {
        val context = currentCoroutineContext()
        val attempts = if (target(ordered.first()).pinnedSize != null) ordered + ordered.first() else ordered
        val fast = http.newBuilder().readTimeout(15, TimeUnit.SECONDS).build()
        for ((index, url) in attempts.withIndex()) {
            context.ensureActive()
            allowed()
            val (part, size) = target(url)
            if ((size == null || part.length() >= size) && part.exists() && !part.delete()) {
                throw IOException("Cannot reset partial file")
            }
            val initial = part.length()
            val request = Request.Builder().url(url).header("User-Agent", agent)
                .header("Accept-Encoding", "identity")
                .apply { if (initial > 0) header("Range", "bytes=$initial-") }.build()
            val last = index == attempts.lastIndex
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
                    var reported = windowAt
                    var previous = windowBytes
                    progress(Progress(host, previous, total ?: -1, 0))
                    receiveBytes(part, total, response.code, response.header("Content-Range"), body.byteStream()) { done ->
                        context.ensureActive()
                        val now = System.nanoTime()
                        val elapsed = (now - windowAt) / 1_000_000
                        if (!last && elapsed >= 15_000 && done != total) {
                            if ((done - windowBytes) * 1000 < 64 * 1024 * elapsed) throw IOException("Slow mirror")
                            windowBytes = done
                            windowAt = now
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
                if (last) throw failure
            }
        }
        error("No download sources")
    }
}
