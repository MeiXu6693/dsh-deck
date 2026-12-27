package com.meixu6693.dshdeck.core.net

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadMirrorTest {
    @Test fun nixAddsOnlyHttpsCachesWithDistinctPriority() {
        val stores = DownloadMirror.nixExtraStores.split(' ')
        assertEquals(listOf("10", "20"), stores.map { it.substringAfter("?priority=") })
        assertEquals(DownloadMirror.NIX_STORES, stores.map { it.substringBefore('?') } + DownloadMirror.NIX_OFFICIAL)
        assertEquals(listOf("https://mirrors.tuna.tsinghua.edu.cn/nix-channels/store",
            "https://mirrors.ustc.edu.cn/nix-channels/store"), stores.map { it.substringBefore('?') })
    }

    @Test
    fun npmRegistriesAreUsedOnlyForInstallFallbacks() {
        assertEquals(
            listOf(DownloadMirror.NPM_MIRROR, DownloadMirror.NPM_OFFICIAL),
            DownloadMirror.NPM_REGISTRIES,
        )
    }

    @Test
    fun probeRanksFastestWorkingMirrorFirst() {
        assertEquals(
            listOf("fast", "slow", "failed"),
            DownloadMirror.ranked(
                listOf(
                    MirrorProbe("slow", bytes = 1_000, millis = 1_000),
                    MirrorProbe("failed", bytes = 0, millis = 100),
                    MirrorProbe("fast", bytes = 2_000, millis = 100),
                ),
            ),
        )
    }

    @Test fun npmProbeRequiresArchiveBytesAndKeepsBothOrigins() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("<html>"))
            server.enqueue(MockResponse().setResponseCode(206)
                .setBody(Buffer().write(byteArrayOf(31, -117, 8, 0, 1))))
            val base = server.url("/").toString().removeSuffix("/")
            suspend fun sample() = DownloadMirror.probe(
                OkHttpClient(), listOf(base), "npm/-/npm.tgz", sampleBytes = 4,
                userAgent = "Deck", gzip = true, quick = true,
            ).single()
            val html = sample()
            val archive = sample()
            assertEquals("invalid gzip", html.error)
            assertEquals(4L, archive.bytes)
            assertEquals("bytes=0-3", server.takeRequest().getHeader("Range"))
            assertEquals(listOf(base, "invalid"), DownloadMirror.ranked(listOf(html.copy(mirror = "invalid"), archive)))
        }
    }

    @Test fun earlyResultsPreserveFallbackOrderAndCancelOutstandingProbes() = runTest {
        var cancelled = false
        val ranked = DownloadMirror.collect(
            listOf(1, 2, 3, 4), enough = { n: Int -> n > 0 }, skipped = { -it },
        ) { n ->
            try {
                delay(if (n == 2) 20_000 else n * 10L)
                if (n == 1) 0 else n
            } finally { if (n == 2) cancelled = true }
        }
        assertEquals(listOf(0, -2, 3, 4), ranked)
        assertEquals(true, cancelled)
        assertEquals(40L, testScheduler.currentTime)
    }

    @Test fun onlyOneGoodSourceHasAShortGraceButFailureDoesNotCutOffLateSuccess() = runTest {
        val results = DownloadMirror.collect(
            listOf(0, 1, 2), enough = { n: Int -> n > 0 }, skipped = { -1 },
        ) { n ->
            delay(n * 2000L)
            n
        }
        assertEquals(listOf(0, 1, -1), results)
        assertEquals(2450L, testScheduler.currentTime)
    }
}
