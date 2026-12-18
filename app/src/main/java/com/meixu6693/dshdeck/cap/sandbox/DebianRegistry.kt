package com.meixu6693.dshdeck.cap.sandbox

import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** Pull only the pinned public Debian layer. The same client handles probes and resume. */
internal class DebianRegistry private constructor(private val recipe: RuntimeRecipe) : Interceptor {
    companion object {
        fun client(base: OkHttpClient, recipe: RuntimeRecipe): OkHttpClient =
            base.newBuilder().followRedirects(false).addInterceptor(DebianRegistry(recipe)).build()
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        if (original.url.toString() !in recipe.rootfsUrls) throw IOException("Unknown rootfs source")
        val size = recipe.rootfsArchive(original.url.toString()).bytes
        val tokenPath = when (original.url.host) {
            "swr.cn-north-4.myhuaweicloud.com" -> "/swr/auth/v2/registry/auth/"
            "docker.1ms.run" -> "/openapi/v1/auth/token"
            else -> null
        }
        var request = if (tokenPath == null) original else {
            val token = anonymousToken(chain, original, tokenPath)
            original.newBuilder().header("Authorization", "Bearer $token").build()
        }
        repeat(5) {
            val response = chain.proceed(request)
            if (!response.isRedirect) {
                try {
                    if (validLength(response, original.header("Range"), size)) return response
                } catch (error: IOException) {
                    response.close()
                    throw error
                }
                response.close()
                throw IOException("Unexpected rootfs response")
            }
            val next = response.use { it.header("Location")?.let(request.url::resolve) }
            if (next == null || !allowedRedirect(original.url.host, next)) {
                throw IOException("Unexpected rootfs redirect")
            }
            // Rebuild from the original request, never from the authenticated pull.
            request = original.newBuilder().url(next).removeHeader("Authorization").build()
        }
        throw IOException("Too many rootfs redirects")
    }

    private fun allowedRedirect(origin: String, next: HttpUrl): Boolean {
        if (!next.isHttps || next.port != 443 || next.username.isNotEmpty() || next.password.isNotEmpty()) return false
        return when (origin) {
            "swr.cn-north-4.myhuaweicloud.com" -> next.host.endsWith(".obs.cn-north-4.myhuaweicloud.com")
            "docker.1ms.run" -> next.host.endsWith(".1ms.run")
            else -> true // Existing HTTPS upstream and GitHub mirrors.
        }
    }

    private fun anonymousToken(chain: Interceptor.Chain, original: Request, path: String): String {
        val swr = original.url.toString() == recipe.swrUrl
        val repository = if (swr) "ddn-k8s/docker.io/debian" else "library/debian"
        val url = original.url.newBuilder().encodedPath(path)
            .addQueryParameter("service", if (swr) "dockyard" else original.url.host)
            .addQueryParameter("scope", "repository:$repository:pull")
            .build()
        val request = original.newBuilder().url(url).removeHeader("Range").build()
        return chain.proceed(request).use { response ->
            if (response.code != 200) throw IOException("Registry unavailable")
            val body = response.peekBody(16_385).string()
            if (body.length > 16_384) throw IOException("Oversized registry response")
            val json = try {
                Json.parseToJsonElement(body) as? JsonObject
            } catch (_: IllegalArgumentException) {
                null
            }
            val token = json?.get("token") as? JsonPrimitive
            token?.takeIf { it.isString }?.content?.takeIf { value ->
                value.isNotEmpty() && value.all { it in '!'..'~' }
            } ?: throw IOException("Invalid registry response")
        }
    }

    // Avoid ranking a small HTML error page ahead of the actual archive.
    private fun validLength(response: Response, range: String?, size: Long): Boolean {
        val length = response.body?.contentLength() ?: return false
        if (response.code == 200) {
            if (length != -1L && length != size) return false
            return response.peekBody(2).bytes().contentEquals(byteArrayOf(0x1f, 0x8b.toByte()))
        }
        if (response.code != 206 || range == null) return false
        val start = range.substringAfter('=').substringBefore('-').toLongOrNull() ?: return false
        val end = range.substringAfter('-').toLongOrNull() ?: (size - 1)
        return response.header("Content-Range") == "bytes $start-$end/$size" &&
            (length == -1L || length == end - start + 1)
    }
}
