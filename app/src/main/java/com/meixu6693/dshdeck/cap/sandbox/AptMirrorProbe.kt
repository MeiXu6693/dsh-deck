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

/** A bounded, disposable sample. APT alone downloads and verifies archives for installation. */
object AptMirrorProbe {
    private val sampleLine = Regex("""DECK_APT_SAMPLE ([1-9][0-9]*) (pool/main/g/gh/gh_[a-zA-Z0-9.+:~-]+_arm64\.deb)""")

    fun sample(line: String): AptPackageSample? {
        val (_, bytes, path) = sampleLine.matchEntire(line)?.groupValues ?: return null
        val size = bytes.toLongOrNull() ?: return null
        return AptPackageSample("debian/$path", size).takeIf { isTrustedPath(it.path) }
    }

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
        return !Regex("%(?!2[bB]|7[eE]|3[aA])").containsMatchIn(path)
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

                    val length = if (code == 206) {
                        val match = CONTENT_RANGE.matchEntire(r.header("Content-Range").orEmpty())
                        if (match == null || match.groupValues[1] != "0" ||
                            match.groupValues[3].toLongOrNull() != sample.bytes ||
                            match.groupValues[2].toLongOrNull() != readLimit - 1
                        ) return fail(code, "range")
                        readLimit
                    } else sample.bytes
                    val declared = r.header("Content-Length")
                    if (declared != null && declared.toLongOrNull() != length) return fail(code, "length")
                    val source = r.body?.source() ?: return fail(code, "body")
                    try {
                        if (!source.rangeEquals(0, okio.ByteString.of(*DEB_MAGIC_BYTES))) return fail(code, "magic")
                        source.skip(readLimit)
                    } catch (e: IOException) {
                        return fail(code, "network")
                    }
                    finish(AptPackageProbe(mirror, readLimit, elapsed(), code))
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
}
