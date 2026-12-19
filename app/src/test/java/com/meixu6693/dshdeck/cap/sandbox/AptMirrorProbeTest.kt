package com.meixu6693.dshdeck.cap.sandbox

import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AptMirrorProbeTest {
    private val sampleBytes = 600_000L
    private val sample = AptPackageSample(
        path = "debian/pool/main/g/git/git_2.39_arm64.deb",
        bytes = sampleBytes,
    )

    private fun deb(size: Int): ByteArray = ByteArray(size).also {
        "!<arch>\n".encodeToByteArray().copyInto(it)
    }

    private fun client(followRedirects: Boolean = false): OkHttpClient = OkHttpClient.Builder()
        .protocols(listOf(Protocol.HTTP_1_1))
        .followRedirects(followRedirects)
        .followSslRedirects(false)
        .build()

    @Test
    fun acceptsOnlyTrustedRelativePoolPaths() {
        val valid = listOf(
            "debian/pool/main/g/git/git_2.39.5-0+deb13u1_arm64.deb",
            "debian/pool/main/liba/libappine/libappine_1.0_all.deb",
            "debian/pool/main/a/a%3ab/a%3ab_1_arm64.deb",
            "debian-security/pool/updates/main/o/openssl/openssl_3.0_arm64.deb",
        )
        for (path in valid) assertTrue(path, AptMirrorProbe.isTrustedPath(path))

        val invalid = listOf(
            "",
            "/debian/pool/main/g/git/git_2.39_arm64.deb",
            "https://deb.debian.org/debian/pool/main/g/git/git_2.39_arm64.deb",
            "debian/pool/main/../git/git_2.39_arm64.deb",
            "debian/pool/main/g/git/../../git_2.39_arm64.deb",
            "debian/pool/main/g/git/%2e%2e/git_2.39_arm64.deb",
            "debian/pool/main/g/git/git%2f2.39_arm64.deb",
            "debian/pool/main/g/git/git%5c2.39_arm64.deb",
            "debian/pool/main/g/git/git%002.39_arm64.deb",
            "debian/pool/main/g/git/git%zz_arm64.deb",
            "debian/pool/main/g/git/git\\2.39_arm64.deb",
            "debian/pool/main/g/git/git_2.39_arm64.deb?x=1",
            "debian/pool/main/g/git/git_2.39_arm64.deb#fragment",
            "debian/pool/main/g/git/git_2.39_arm64.deb ",
            "debian/pool/main/g/git/",
            "debian/main/g/git/git_2.39_arm64.deb",
            "debian-security/dists/trixie/Release",
            "other/pool/main/g/git/git_2.39_arm64.deb",
            "debian/pool/main/g/git/git_2.39_arm64.deb/child",
        )
        for (path in invalid) assertFalse(path, AptMirrorProbe.isTrustedPath(path))
        assertFalse(AptMirrorProbe.isTrustedPath("debian/pool/main/g/git/file.deb\n"))
        assertFalse(AptMirrorProbe.isTrustedPath("debian/pool/main/g/git/file.deb\r"))
    }

    @Test
    fun a1ProbesRealDebBodiesWithBoundedRangesAndRejectsBadResponses() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                val range = request.getHeader("Range")
                return when {
                    path.startsWith("/fast/") ->
                        if (range == "bytes=0-524287") {
                            MockResponse().setResponseCode(206)
                                .setHeader("Content-Range", "bytes 0-524287/$sampleBytes")
                                .setBody(Buffer().write(deb(524_288)))
                        } else {
                            MockResponse().setResponseCode(416)
                        }
                    path.startsWith("/slow/") ->
                        MockResponse().setResponseCode(206)
                            .setHeader("Content-Range", "bytes 0-524287/$sampleBytes")
                            .setHeadersDelay(150, TimeUnit.MILLISECONDS)
                            .setBody(Buffer().write(deb(524_288)))
                    path.startsWith("/missing/") -> MockResponse().setResponseCode(404)
                    path.startsWith("/html/") -> MockResponse().setResponseCode(200)
                        .setHeader("Content-Type", "text/html")
                        .setBody(Buffer().write(ByteArray(sampleBytes.toInt()).also { bytes ->
                            "<html>error</html>".encodeToByteArray().copyInto(bytes)
                        }))
                    path.startsWith("/redirect/") -> MockResponse().setResponseCode(302)
                        .setHeader("Location", "/fast/${sample.path}")
                    path.startsWith("/badrange/") -> MockResponse().setResponseCode(206)
                        .setHeader("Content-Range", "bytes 10-524297/$sampleBytes")
                        .setBody(Buffer().write(deb(524_288)))
                    path.startsWith("/badlength/") -> MockResponse().setResponseCode(206)
                        .setHeader("Content-Range", "bytes 0-524287/${sampleBytes + 1}")
                        .setBody(Buffer().write(deb(524_288)))
                    path.startsWith("/http200/") -> MockResponse().setResponseCode(200)
                        .setBody(Buffer().write(deb(sampleBytes.toInt())))
                    path.startsWith("/badmagic/") -> MockResponse().setResponseCode(206)
                        .setHeader("Content-Range", "bytes 0-524287/$sampleBytes")
                        .setBody(Buffer().write(ByteArray(524_288)))
                    path.startsWith("/disconnect/") -> MockResponse().setResponseCode(206)
                        .setHeader("Content-Range", "bytes 0-524287/$sampleBytes")
                        .setBody(Buffer().write(deb(524_288)))
                        .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
                    else -> MockResponse().setResponseCode(500)
                }
            }
        }
        server.start()
        try {
            fun base(name: String) = server.url("/$name").toString().removeSuffix("/")
            val mirrors = listOf(
                base("fast"),
                base("slow"),
                base("missing"),
                base("html"),
                base("redirect"),
                base("badrange"),
                base("badlength"),
                base("http200"),
                base("badmagic"),
                base("disconnect"),
            )
            val budget = AptProbeBudget(
                perSourceBytes = 512 * 1024,
                totalBytes = mirrors.size * 512 * 1024,
                timeoutMs = 5_000,
            )
            val results = AptMirrorProbe.probePackages(client(), mirrors, sample, budget)
            assertEquals(mirrors, results.map { it.mirror })

            val fast = results[0]
            assertTrue(fast.failure, fast.valid)
            assertEquals(524_288L, fast.bytes)
            assertEquals(206, fast.status)
            assertTrue(fast.rate > 0)

            val slow = results[1]
            assertTrue(slow.valid)
            assertTrue(slow.millis >= 150)
            assertTrue("slow must rank behind fast", fast.rate > slow.rate)

            assertEquals(404, results[2].status)
            assertFalse(results[2].valid)
            assertEquals(0L, results[2].bytes)

            assertFalse(results[3].valid)
            assertTrue(results[3].failure, results[3].failure?.contains("html") == true || results[3].failure?.contains("magic") == true)

            assertFalse(results[4].valid)
            assertTrue(results[4].failure?.contains("redirect") == true)

            assertFalse(results[5].valid)
            assertFalse(results[6].valid)

            val http200 = results[7]
            assertTrue(http200.failure, http200.valid)
            assertEquals(200, http200.status)
            assertEquals(524_288L, http200.bytes)

            assertFalse(results[8].valid)
            assertTrue(results[8].failure?.contains("magic") == true)
            assertFalse(results[9].valid)
            assertTrue(results[9].failure.orEmpty().contains("network"))

            val sawIdentity = mutableSetOf<String>()
            val targetHits = java.util.concurrent.atomic.AtomicInteger()
            var request: RecordedRequest?
            while (true) {
                request = server.takeRequest(50, TimeUnit.MILLISECONDS) ?: break
                request.getHeader("Accept-Encoding")?.let { sawIdentity += it }
                if (request.path.orEmpty().startsWith("/fast/") &&
                    request.path.orEmpty().contains("redirect") == false
                ) {
                    // Count normal fast requests; the redirect target must never be requested.
                }
                if (request.path.orEmpty() == "/fast/${sample.path}") targetHits.incrementAndGet()
            }
            assertTrue("probe must ask for identity encoding", sawIdentity.all { it == "identity" })
            assertEquals("redirects must not be followed", 1, targetHits.get())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun totalBodyBudgetIsSplitAcrossSourcesAndNeverExceeded() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.getHeader("Range") ?: return MockResponse().setResponseCode(416)
                val end = range.removePrefix("bytes=0-").toIntOrNull() ?: return MockResponse().setResponseCode(416)
                val size = end + 1
                return MockResponse().setResponseCode(206)
                    .setHeader("Content-Range", "bytes 0-$end/$sampleBytes")
                    .setBody(Buffer().write(deb(size)))
            }
        }
        server.start()
        try {
            val mirrors = (0 until 4).map { server.url("/m$it").toString().removeSuffix("/") }
            val budget = AptProbeBudget(perSourceBytes = 512 * 1024, totalBytes = 200_000, timeoutMs = 5_000)
            val results = AptMirrorProbe.probePackages(client(), mirrors, sample, budget)
            assertTrue(results.all { it.valid })
            assertTrue(results.all { it.bytes == 50_000L })
            assertEquals(200_000L, results.sumOf { it.bytes })
            val first = server.takeRequest(1, TimeUnit.SECONDS)!!
            assertEquals("bytes=0-49999", first.getHeader("Range"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun a2TimeoutCancelsTheRequestAndReturnsWithinTheBudget() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(206)
                    .setHeader("Content-Range", "bytes 0-524287/$sampleBytes")
                    .setHeadersDelay(2, TimeUnit.SECONDS)
                    .setBody(Buffer().write(deb(524_288)))
        }
        server.start()
        try {
            val mirror = server.url("/slow").toString().removeSuffix("/")
            val started = System.nanoTime()
            val results = AptMirrorProbe.probePackages(
                client(),
                listOf(mirror),
                sample,
                AptProbeBudget(timeoutMs = 250),
            )
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertEquals(1, results.size)
            assertFalse(results[0].valid)
            assertEquals(0L, results[0].bytes)
            assertTrue(results[0].failure, results[0].failure?.contains("timeout") == true)
            assertTrue("probe exceeded wall budget: ${elapsedMs}ms", elapsedMs < 1_500)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun invalidMirrorOrSampleFailsClosedWithoutRequest() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val base = server.url("/unused").toString().removeSuffix("/")
            val badSample = AptPackageSample("debian/pool/../evil.deb", 100)
            val invalid = AptMirrorProbe.probePackages(client(), listOf(base), badSample, AptProbeBudget())
            assertEquals(1, invalid.size)
            assertFalse(invalid[0].valid)
            assertEquals(0, server.requestCount)

            val badMirror = AptMirrorProbe.probePackages(
                client(),
                listOf("http://user:secret@localhost:${server.port}/x?y=1"),
                sample,
                AptProbeBudget(),
            )
            assertFalse(badMirror[0].valid)
            assertEquals(0, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun choosesLargeGitOrGhArm64OrAllPackageFromPlan() {
        val preferred = AptMirrorProbe.chooseSample(
            listOf(
                AptPlanEntry("bash_5.2_all.deb", "debian/pool/main/b/bash/bash_5.2_all.deb", 1_000_000),
                AptPlanEntry("git_2.39_arm64.deb", "debian/pool/main/g/git/git_2.39_arm64.deb", 5_000_000),
                AptPlanEntry("gh_2.45_arm64.deb", "debian/pool/main/g/gh/gh_2.45_arm64.deb", 6_000_000),
                AptPlanEntry(
                    "python3_3.11_armel.deb",
                    "debian/pool/main/p/python3/python3_3.11_armel.deb",
                    9_000_000,
                ),
            ),
        )
        assertNotNull(preferred)
        assertEquals("gh_2.45_arm64.deb", preferred!!.path.substringAfterLast('/'))
        assertEquals(6_000_000L, preferred.bytes)

        val fallback = AptMirrorProbe.chooseSample(
            listOf(
                AptPlanEntry("big_armel.deb", "debian/pool/main/b/big/big_armel.deb", 9_000_000),
                AptPlanEntry(
                    "python3_3.11_arm64.deb",
                    "debian/pool/main/p/python3/python3_3.11_arm64.deb",
                    4_000_000,
                ),
                AptPlanEntry("bad_arm64.deb", "debian/pool/../bad_arm64.deb", 8_000_000),
            ),
        )
        assertEquals("python3_3.11_arm64.deb", fallback?.path?.substringAfterLast('/'))
        assertEquals(4_000_000L, fallback?.bytes)
        assertEquals(null, AptMirrorProbe.chooseSample(emptyList()))
    }

    @Test
    fun a2ProbePreservesClientProxyForEveryMirror() = runBlocking {
        val proxy = MockWebServer()
        proxy.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.getHeader("Range")
                    ?: return MockResponse().setResponseCode(416)
                val end = range.removePrefix("bytes=0-").toIntOrNull()
                    ?: return MockResponse().setResponseCode(416)
                return MockResponse().setResponseCode(206)
                    .setHeader("Content-Range", "bytes 0-$end/$sampleBytes")
                    .setBody(Buffer().write(deb(end + 1)))
            }
        }
        proxy.start()
        try {
            val client = OkHttpClient.Builder()
                .protocols(listOf(Protocol.HTTP_1_1))
                .followRedirects(false)
                .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress(proxy.hostName, proxy.port)))
                .build()
            val mirrors = listOf("http://mirror-a.invalid", "http://mirror-b.invalid")
            val results = AptMirrorProbe.probePackages(
                client,
                mirrors,
                sample,
                AptProbeBudget(perSourceBytes = 4096, totalBytes = 8192),
                "DeckTest",
            )
            assertTrue(results.all { it.valid })
            val hosts = mutableSetOf<String>()
            repeat(2) {
                val request = proxy.takeRequest(2, TimeUnit.SECONDS)
                assertNotNull(request)
                val host = request!!.getHeader("Host").orEmpty().substringBefore(':')
                    .ifEmpty { request.requestUrl?.host.orEmpty() }
                hosts += host
            }
            assertEquals(setOf("mirror-a.invalid", "mirror-b.invalid"), hosts)
        } finally {
            proxy.shutdown()
        }
    }

    @Test
    fun cancellingProbeCancelsTheInFlightCallPromptly() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(206)
                    .setHeader("Content-Range", "bytes 0-524287/$sampleBytes")
                    .setHeadersDelay(2, TimeUnit.SECONDS)
                    .setBody(Buffer().write(deb(524_288)))
        }
        server.start()
        try {
            val mirror = server.url("/slow").toString().removeSuffix("/")
            val started = System.nanoTime()
            val job = launch(Dispatchers.Default) {
                AptMirrorProbe.probePackages(
                    client(),
                    listOf(mirror),
                    sample,
                    AptProbeBudget(timeoutMs = 5_000),
                )
            }
            delay(200)
            job.cancelAndJoin()
            val elapsed = (System.nanoTime() - started) / 1_000_000
            assertTrue("cancellation took ${elapsed}ms", elapsed < 1_500)
            assertEquals(1, server.requestCount)
        } finally {
            server.shutdown()
        }
    }
}
