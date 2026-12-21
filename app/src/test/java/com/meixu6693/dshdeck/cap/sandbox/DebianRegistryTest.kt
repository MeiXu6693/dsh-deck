package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.core.net.DownloadMirror
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class DebianRegistryTest {
    private val recipe = RuntimeRecipe.parse(File("src/main/assets/appine/MANIFEST.json").readText())
    private val urls = recipe.rootfsUrls

    private fun client(reply: (Request) -> Response): OkHttpClient =
        DebianRegistry.client(OkHttpClient(), recipe).newBuilder().addInterceptor { reply(it.request()) }.build()

    private fun Request.result(code: Int, data: String = "", redirect: String? = null) =
        Response.Builder().request(this).protocol(Protocol.HTTP_1_1).code(code).message("test")
            .apply { if (redirect != null) header("Location", redirect) }
            .body(data.toResponseBody()).build()

    @Test fun anonymousPullOnlySendsAuthorizationToThePinnedLayerAndPreservesRange() {
        val cdns = listOf(
            "bucket.obs.cn-north-4.myhuaweicloud.com", "cloudfront-docker-cf.mrs.1ms.run",
        )
        val paths = listOf("/swr/auth/v2/registry/auth/", "/openapi/v1/auth/token")
        for ((index, cdn) in cdns.withIndex()) {
            val size = recipe.rootfsArchive(urls[index]).bytes
            val range = "bytes=${size - 7}-"
            val requests = mutableListOf<Request>()
            val client = client { req ->
                requests += req
                when (requests.size) {
                    1 -> req.result(200, """{"token":"fixture"}""")
                    2 -> req.result(307, redirect = "https://$cdn/blob?temp=example")
                    else -> req.result(206, "resumed").newBuilder()
                        .header("Content-Range", "bytes ${size - 7}-${size - 1}/$size").build()
                }
            }
            assertFalse(client.followRedirects)
            val request = Request.Builder().url(urls[index]).header("Range", range).build()
            client.newCall(request).execute().use { assertEquals("resumed", it.body!!.string()) }
            assertEquals(3, requests.size)
            val auth = requests.first()
            assertEquals(request.url.host, auth.url.host)
            assertEquals(paths[index], auth.url.encodedPath)
            val repo = if (index == 0) "ddn-k8s/docker.io/debian" else "library/debian"
            assertEquals("repository:$repo:pull", auth.url.queryParameter("scope"))
            assertEquals(if (index == 0) "dockyard" else request.url.host, auth.url.queryParameter("service"))
            assertEquals(request.url, requests[1].url)
            assertEquals(cdn, requests.last().url.host)
            assertEquals(listOf(null, "Bearer fixture", null), requests.map { it.header("Authorization") })
            assertEquals(listOf(null, range, range), requests.map { it.header("Range") })
        }
    }

    @Test fun failedAuthorizationOrInvalidRedirectCannotSendAnotherRequest() {
        for (mode in listOf("authRedirect", "html", "oversized", "downgrade", "unknown")) {
            var calls = 0
            val client = client { req ->
                calls++
                check(calls <= 2)
                when {
                    mode == "authRedirect" -> req.result(302, redirect = "https://other.example/")
                    mode == "html" -> req.result(200, "<html>")
                    mode == "oversized" -> req.result(200, "a".repeat(17000))
                    calls == 1 -> req.result(200, """{"token":"fixture"}""")
                    mode == "downgrade" -> req.result(307, redirect = "http://bucket.obs.cn-north-4.myhuaweicloud.com/")
                    else -> req.result(307, redirect = "https://obs.cn-north-4.myhuaweicloud.com.other.example/")
                }
            }
            assertThrows(IOException::class.java) {
                client.newCall(Request.Builder().url(urls.first()).build()).execute().close()
            }
            assertEquals(if (mode in listOf("downgrade", "unknown")) 2 else 1, calls)
        }
    }

    @Test fun unknownLengthHtmlCannotReplaceAResumableArchive() {
        val client = client { req ->
            val html = "<html>".toResponseBody()
            req.result(200).newBuilder().body(object : okhttp3.ResponseBody() {
                override fun contentType() = null
                override fun contentLength() = -1L
                override fun source() = html.source()
            }).build()
        }
        assertThrows(IOException::class.java) {
            val request = Request.Builder().url(recipe.rootfsUrl).header("Range", "bytes=256-").build()
            client.newCall(request).execute().close()
        }
    }

    @Test fun actualBlobProbesRankValidBytesAheadOfBadRegistryAndProxyResponses() = runBlocking {
        val client = client { req ->
            when {
                req.url.encodedPath.endsWith("/token") || req.url.encodedPath.endsWith("/auth/") -> req.result(503)
                req.url.host == "raw.githubusercontent.com" -> req.result(206, "data").newBuilder()
                    .header("Content-Range", "bytes 0-3/49770086").build()
                req.url.host == "gh-proxy.com" -> req.result(200, "<html>")
                else -> req.result(206, "oops").newBuilder().header("Content-Range", "bytes 0-3/4").build()
            }
        }
        val probes = DownloadMirror.probe(client, urls, "", sampleBytes = 4, userAgent = "test")
        assertEquals(listOf(0L, 0L, 4L, 0L, 0L), probes.map { it.bytes })
        assertEquals(recipe.rootfsUrl, DownloadMirror.ranked(probes).first())
    }
}
