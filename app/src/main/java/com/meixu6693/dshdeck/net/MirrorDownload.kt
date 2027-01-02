package com.meixu6693.dshdeck.net

import com.meixu6693.dshdeck.cap.sandbox.receiveBytes
import com.meixu6693.dshdeck.core.net.DownloadMirror
import com.meixu6693.dshdeck.core.net.MirrorProbe
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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
    private const val APK_SAMPLE = 64 * 1024

    suspend fun rankApk(
        http: OkHttpClient, sources: List<String>, agent: String, offset: Long, size: Long?,
    ): List<String> {
        if (sources.size < 2 || size != null && size - offset <= APK_SAMPLE) return sources
        return DownloadMirror.ranked(probe(http, sources, agent, offset, APK_SAMPLE, size))
    }

    private suspend fun probe(
        http: OkHttpClient, sources: List<String>, agent: String, offset: Long = 0,
        sample: Int = if (offset == 0L) 256 * 1024 else SAMPLE, expectedSize: Long? = null,
    ) =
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
            sampleBytes = sample, expectedSize = expectedSize,
            timeoutMs = 5500, userAgent = agent, quick = true, offset = offset,
        )

    suspend fun transfer(
        http: OkHttpClient, ordered: List<String>, agent: String,
        target: (String) -> Target, verify: (String) -> Unit,
        allowed: () -> Unit = {}, onCall: (Call) -> Unit = {}, apk: Boolean = false, progress: (Progress) -> Unit,
    ): String = coroutineScope {
        val context = currentCoroutineContext()
        val attempts = ArrayDeque(ordered)
        if (target(ordered.first()).pinnedSize != null) attempts.addLast(ordered.first())
        // Only promote each alternative once. Keep the working route as a fallback.
        val promoted = mutableSetOf<String>()
        val sample = if (apk) APK_SAMPLE else SAMPLE
        val windowMs = if (apk) 6_000L else 15_000L
        val slowRate = if (apk) 256 * 1024 else 64 * 1024
        val cooldown = TimeUnit.SECONDS.toNanos(if (apk) 20L else 60L)
        val fast = http.newBuilder().readTimeout(if (apk) 10L else 15L, TimeUnit.SECONDS).build()
        val tried = mutableSetOf<String>()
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
            tried.add(url)
            val call = (if (last) http else fast).newCall(request)
            onCall(call)
            context.ensureActive()
            val host = request.url.host
            progress(Progress(host, initial, size ?: -1, 0))
            var pending: Deferred<MirrorProbe?>? = null
            var replacement: File? = null
            try {
                call.execute().use { response ->
                    context.ensureActive()
                    if (!apk && response.code == 416) part.delete()
                    if (response.code == 206 && size == null) throw IOException("Unsolicited range")
                    val body = response.body ?: throw IOException("Empty response")
                    if (apk && initial > 0 && response.code == 200) {
                        if (body.contentLength() >= 0 && body.contentLength() != size) throw IOException("Wrong size")
                        // Prefer a peer that can resume. Retry this full response only as a fallback.
                        if (attempts.any { it !in tried }) {
                            if (url !in attempts) attempts.addLast(url)
                            throw IOException("Range ignored")
                        }
                        replacement = File(part.path + ".full")
                    }
                    val total = size ?: body.contentLength().takeIf { it >= 0 }
                    var windowBytes = if (response.code == 206) initial else 0L
                    var windowAt = System.nanoTime()
                    var nextProbe = windowAt
                    var reported = windowAt
                    var previous = windowBytes
                    progress(Progress(host, previous, total ?: -1, 0))
                    val output = replacement ?: part
                    receiveBytes(output, total, response.code, response.header("Content-Range"), body.byteStream()) { done ->
                        context.ensureActive()
                        val now = System.nanoTime()
                        val elapsed = (now - windowAt) / 1_000_000
                        if (done != total && (elapsed >= windowMs || pending?.isCompleted == true)) {
                            val rate = (done - windowBytes) * 1000 / elapsed
                            if (rate < slowRate && now >= nextProbe && pending == null && replacement == null) {
                                if (!apk && size == null && !last) throw IOException("Slow mirror")
                                val peers = ordered.filter { it != url && it !in promoted && target(it) == current }
                                if (peers.isNotEmpty() && size != null && size - done >= 4 * SAMPLE) {
                                    allowed()
                                    pending = async(Dispatchers.IO) {
                                        probe(http, peers, agent, done, sample, if (apk) size else null)
                                            .filter { it.error == null && it.bytes == sample.toLong() }
                                            .maxByOrNull { it.rate }
                                    }
                                }
                                nextProbe = now + cooldown
                            }
                            val check = pending
                            if (check != null && (!apk || check.isCompleted)) {
                                pending = null
                                val best = check.await()
                                if (best != null && best.rate >= rate * 1.5 && size != null && size - done >= 4 * SAMPLE &&
                                    (!apk || rate < slowRate && size - done > 8 * rate)) {
                                    promoted.add(best.mirror)
                                    attempts.remove(best.mirror)
                                    attempts.addFirst(best.mirror)
                                    if (url !in attempts) attempts.addLast(url)
                                    throw IOException("Faster mirror available")
                                }
                            }
                            if (pending == null) {
                                windowBytes = done
                                windowAt = System.nanoTime()
                            }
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
                if (replacement?.renameTo(part) == false) throw IOException("Cannot replace partial file")
                try {
                    verify(url)
                } catch (e: Exception) {
                    part.delete()
                    // A complete APK failed verification, even if the transfer resumed.
                    // Keep other mirrors, but don't pay for the same rejected file twice.
                    if (apk) attempts.remove(url)
                    throw e
                }
                context.ensureActive()
                return@coroutineScope url
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                context.ensureActive()
                if (size == null) part.delete()
                if (attempts.isEmpty()) throw failure
            } finally {
                pending?.cancel()
                replacement?.delete()
            }
        }
        error("No download sources")
    }
}
