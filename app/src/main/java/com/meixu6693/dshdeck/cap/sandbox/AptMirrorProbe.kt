package com.meixu6693.dshdeck.cap.sandbox

import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import kotlin.coroutines.resume

data class AptPackageSample(
    val path: String,
    val bytes: Long,
)

data class AptProbeBudget(
    val perSourceBytes: Int = 512 * 1024,
    val totalBytes: Int = 2 * 1024 * 1024,
    val timeoutMs: Long = 5_000,
)

data class AptPackageProbe(
    val mirror: String,
    val bytes: Long,
    val millis: Long,
    val status: Int = 0,
    val failure: String? = null,
) {
    val valid: Boolean get() = failure == null && bytes > 0 && millis >= 0
    val rate: Double get() = if (valid) bytes * 1000.0 / maxOf(millis, 1L) else 0.0
}

data class AptPlanEntry(
    val name: String,
    val path: String,
    val bytes: Long,
)

/**
 * Probes the real .deb selected from apt-get --print-uris. Requests are bounded
 * Range reads with identity encoding, validation of the Debian archive header,
 * status/range/length checks and a shared wall-clock budget.
 */
object AptMirrorProbe {
    private const val DEB_MAGIC = "!<arch>\n"
    private val DEB_MAGIC_BYTES = DEB_MAGIC.encodeToByteArray()
    private val CONTENT_RANGE = Regex("""bytes (\d+)-(\d+)/(\d+)""")
    private val SAFE_MIRROR = Regex("""https?://[A-Za-z0-9.:\[\]-]+(?:/[A-Za-z0-9._~@:/+%-]*)?""")

    fun isTrustedPath(path: String): Boolean {
        if (path.isEmpty() || path.length > 512) return false
        if (!path.startsWith("debian/pool/") && !path.startsWith("debian-security/pool/")) return false
        if (!path.endsWith(".deb") || path.length <= ".deb".length) return false
        if (path.any { it.code !in 0x21..0x7e }) return false
        if (path.contains('\\') || path.contains('?') || path.contains('#')) return false
        if (path.contains("//")) return false
        val parts = path.split('/')
        if (parts.size < 5) return false
        if (parts.any { it.isEmpty() || it == "." || it == ".." }) return false
        var index = 0
        while (index < path.length) {
            if (path[index] == '%') {
                if (index + 2 >= path.length) return false
                val hi = hex(path[index + 1]) ?: return false
                val lo = hex(path[index + 2]) ?: return false
                val decoded = (hi shl 4) or lo
                if (decoded == 0x00 || decoded == 0x2f || decoded == 0x5c ||
                    decoded == 0x2e || decoded == 0x25
                ) return false
                index += 3
            } else {
                index++
            }
        }
        return true
    }

    fun chooseSample(entries: List<AptPlanEntry>): AptPackageSample? {
        val eligible = entries.filter { entry ->
            entry.bytes >= DEB_MAGIC_BYTES.size &&
                (entry.name.endsWith("_arm64.deb") || entry.name.endsWith("_all.deb")) &&
                isTrustedPath(entry.path)
        }
        if (eligible.isEmpty()) return null
        val preferred = eligible.filter {
            val packageName = it.name.substringBefore('_')
            (packageName == "git" || packageName == "gh") && it.bytes >= 256L * 1024
        }
        val pool = preferred.ifEmpty { eligible }
        val pick = pool.maxByOrNull { it.bytes } ?: return null
        return AptPackageSample(pick.path, pick.bytes)
    }

    suspend fun probePackages(
        client: OkHttpClient,
        mirrors: List<String>,
        sample: AptPackageSample,
        budget: AptProbeBudget,
        userAgent: String = "Deck",
    ): List<AptPackageProbe> {
        val sampleValid = sample.bytes >= DEB_MAGIC_BYTES.size && isTrustedPath(sample.path)
        val perSource = if (mirrors.isEmpty()) 0L else {
            val fair = budget.totalBytes.toLong().coerceAtLeast(0) / mirrors.size
            minOf(budget.perSourceBytes.toLong().coerceAtLeast(0), fair, sample.bytes)
        }
        if (!sampleValid || perSource < DEB_MAGIC_BYTES.size || budget.timeoutMs <= 0) {
            val reason = when {
                !sampleValid -> "invalid sample"
                perSource < DEB_MAGIC_BYTES.size -> "budget"
                else -> "timeout"
            }
            return mirrors.map { AptPackageProbe(it, 0, 0, 0, reason) }
        }
        val probeClient = client.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
        val started = System.nanoTime()
        val deadline = started + budget.timeoutMs * 1_000_000L
        return coroutineScope {
            mirrors.map { mirror ->
                async(Dispatchers.IO) {
                    val begin = System.nanoTime()
                    val validMirror = validMirror(mirror)
                    if (!validMirror) {
                        return@async AptPackageProbe(mirror, 0, elapsed(begin), 0, "invalid mirror")
                    }
                    val remainingMs = (deadline - System.nanoTime()) / 1_000_000L
                    if (remainingMs <= 0) {
                        return@async AptPackageProbe(mirror, 0, elapsed(begin), 0, "timeout")
                    }
                    withTimeoutOrNull(remainingMs) {
                        probeOne(probeClient, mirror, sample, perSource, userAgent)
                    } ?: AptPackageProbe(mirror, 0, elapsed(begin), 0, "timeout")
                }
            }.awaitAll()
        }
    }

    private suspend fun probeOne(
        client: OkHttpClient,
        mirror: String,
        sample: AptPackageSample,
        readLimit: Long,
        userAgent: String,
    ): AptPackageProbe = suspendCancellableCoroutine { continuation ->
        val started = System.nanoTime()
        var finished = false
        fun elapsed(): Long = maxOf(1L, (System.nanoTime() - started) / 1_000_000L)
        fun finish(probe: AptPackageProbe) {
            if (finished) return
            finished = true
            if (continuation.isActive) runCatching { continuation.resume(probe) }
        }
        fun fail(status: Int, reason: String) {
            finish(AptPackageProbe(mirror, 0, elapsed(), status, reason))
        }

        val base = mirror.trimEnd('/')
        val request = try {
            Request.Builder()
                .url("$base/${sample.path}")
                .header("User-Agent", userAgent)
                .header("Accept-Encoding", "identity")
                .header("Range", "bytes=0-${readLimit - 1}")
                .build()
        } catch (failure: IllegalArgumentException) {
            fail(0, "invalid url")
            return@suspendCancellableCoroutine
        }
        val call = client.newCall(request)
        continuation.invokeOnCancellation { runCatching { call.cancel() } }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                fail(0, "network:${e.javaClass.simpleName}")
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { r ->
                    val code = r.code
                    if (code in 300..399) {
                        fail(code, "redirect")
                        return
                    }
                    if (code != 200 && code != 206) {
                        fail(code, "http $code")
                        return
                    }
                    val contentType = r.header("Content-Type").orEmpty().lowercase(Locale.ROOT)
                    if (contentType.startsWith("text/") || "html" in contentType) {
                        fail(code, "html")
                        return
                    }

                    var limit = readLimit
                    if (code == 206) {
                        val match = CONTENT_RANGE.matchEntire(r.header("Content-Range")?.trim().orEmpty())
                        if (match == null) {
                            fail(code, "range")
                            return
                        }
                        val start = match.groupValues[1].toLongOrNull()
                        val end = match.groupValues[2].toLongOrNull()
                        val total = match.groupValues[3].toLongOrNull()
                        val requestedEnd = readLimit - 1
                        if (start != 0L || end == null || end < 0L || total == null) {
                            fail(code, "range")
                            return
                        }
                        if (total != sample.bytes) {
                            fail(code, "length")
                            return
                        }
                        if (end > requestedEnd) {
                            fail(code, "range")
                            return
                        }
                        val rangeLength = end + 1
                        val declared = r.header("Content-Length")?.toLongOrNull()
                        if (declared != null && declared != rangeLength) {
                            fail(code, "length")
                            return
                        }
                        limit = minOf(limit, rangeLength)
                    } else {
                        val declared = r.header("Content-Length")?.toLongOrNull()
                        if (declared != null && declared != sample.bytes) {
                            fail(code, "length")
                            return
                        }
                    }
                    if (limit < DEB_MAGIC_BYTES.size) {
                        fail(code, "length")
                        return
                    }

                    val stream = r.body?.byteStream()
                    if (stream == null) {
                        fail(code, "body")
                        return
                    }
                    val prefix = ByteArray(DEB_MAGIC_BYTES.size)
                    var prefixRead = 0
                    var read = 0L
                    try {
                        stream.use { input ->
                            val buffer = ByteArray(64 * 1024)
                            while (read < limit) {
                                val want = minOf(buffer.size.toLong(), limit - read).toInt()
                                val count = input.read(buffer, 0, want)
                                if (count < 0) break
                                if (count == 0) continue
                                if (prefixRead < prefix.size) {
                                    val copy = minOf(count, prefix.size - prefixRead)
                                    System.arraycopy(buffer, 0, prefix, prefixRead, copy)
                                    prefixRead += copy
                                }
                                read += count
                            }
                        }
                    } catch (failure: IOException) {
                        fail(code, "network:${failure.javaClass.simpleName}")
                        return
                    }
                    if (read != limit || prefixRead != prefix.size) {
                        fail(code, "length")
                        return
                    }
                    if (!prefix.contentEquals(DEB_MAGIC_BYTES)) {
                        fail(code, "magic")
                        return
                    }
                    finish(AptPackageProbe(mirror, read, elapsed(), code, null))
                }
            }
        })
    }

    private fun validMirror(mirror: String): Boolean {
        if (mirror.length > 512 || !SAFE_MIRROR.matches(mirror)) return false
        val url = mirror.toHttpUrlOrNull() ?: return false
        return url.username.isEmpty() && url.password.isEmpty() &&
            url.query == null && url.fragment == null
    }

    private fun elapsed(started: Long): Long = maxOf(1L, (System.nanoTime() - started) / 1_000_000L)

    private fun hex(c: Char): Int? = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> null
    }
}
