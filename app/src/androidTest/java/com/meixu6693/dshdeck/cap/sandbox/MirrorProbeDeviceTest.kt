package com.meixu6693.dshdeck.cap.sandbox

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.meixu6693.dshdeck.core.sandbox.AppineEnvironment
import com.meixu6693.dshdeck.core.net.DownloadMirror
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Device check for the first-run mirror speed test. Does not require the runtime to be installed. */
@RunWith(AndroidJUnit4::class)
class MirrorProbeDeviceTest {
    @Test
    fun guestEnvironmentDoesNotOverrideUserRegistryOrProxy() {
        val env = AppineEnvironment.base(home = "/root", network = true)
        assertFalse(env.containsKey("npm_config_registry"))
        assertFalse(env.keys.any { it.lowercase() in setOf("http_proxy", "https_proxy", "all_proxy") })
    }

    @Test
    fun probesPinnedRootfsMirrorsOverHttp11() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val recipe = RuntimeRecipe.parse(
            context.assets.open(BundledRuntime.ASSET).bufferedReader().use { it.readText() },
        )
        val mirrors = recipe.rootfsUrls
        val client = OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .followSslRedirects(false)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .build()
        val instrument = InstrumentationRegistry.getInstrumentation()
        val version = instrument.targetContext.packageManager
            .getPackageInfo(instrument.targetContext.packageName, 0).versionName ?: "Android"
        val probes = DownloadMirror.probe(
            DebianRegistry.client(client, recipe), mirrors, "", sampleBytes = 256 * 1024,
            userAgent = "Deck/$version",
        )
        val status = instrument
        for (probe in probes) {
            val info = android.os.Bundle()
            info.putString(
                "deckStage",
                "mirror=${probe.mirror} bytes=${probe.bytes} ms=${probe.millis} " +
                    "code=${probe.code} error=${probe.error} rate=${probe.rate.toLong()}",
            )
            status.sendStatus(2, info)
        }
        val info = android.os.Bundle()
        info.putString("deckStage", "ranked=${DownloadMirror.ranked(probes)}")
        status.sendStatus(2, info)
        assertTrue(DownloadMirror.ranked(probes).toSet() == mirrors.toSet())
        assertTrue("no mirror produced bytes", probes.any { it.bytes > 0 })
    }

    @Test
    fun bundledInitScriptHasPhasedAptProtocol() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val script = context.assets.open(BundledRuntime.SCRIPT).bufferedReader().use { it.readText() }
        for (token in listOf(
            "index|fetch|finish",
            "mirror+file:/etc/apt/deck-main.list",
            "mirror+file:/etc/apt/deck-security.list",
            "Signed-By: /usr/share/keyrings/debian-archive-keyring.pgp",
            "DECK_APT_SAMPLE",
            "APT::Status-Fd=3",
            "DECK_APT_RETRY",
            "DECK_APT_DOWNLOADED",
            "DECK_APT_UNPACK",
            "DECK_APT_INSTALLED",
            "DECK_BWRAP_OK",
            "DECK_DEBIAN_OK",
        )) {
            assertTrue("bundled init missing $token", script.contains(token))
        }
    }

    @Test
    fun aptPackageProbeRejectsHtmlAndAcceptsDebHeaderOnDevice() = runBlocking {
        val server = MockWebServer()
        val bodySize = 1024
        val deb = ByteArray(bodySize).also { "!<arch>\n".encodeToByteArray().copyInto(it) }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.path.orEmpty().startsWith("/ok/")) {
                    MockResponse().setResponseCode(206)
                        .setHeader("Content-Range", "bytes 0-${bodySize - 1}/$bodySize")
                        .setBody(Buffer().write(deb))
                } else {
                    MockResponse().setResponseCode(200)
                        .setHeader("Content-Type", "text/html")
                        .setBody("<html>not a package</html>")
                }
        }
        server.start()
        try {
            val base = server.url("/").toString().removeSuffix("/")
            val client = OkHttpClient.Builder()
                .protocols(listOf(Protocol.HTTP_1_1))
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
            val sample = AptPackageSample("debian/pool/main/d/demo/demo_1_arm64.deb", 1024)
            val results = AptMirrorProbe.probePackages(
                client,
                listOf("$base/ok", "$base/html"),
                sample,
                AptProbeBudget(),
            )
            assertEquals(2, results.size)
            assertTrue(results[0].failure, results[0].valid)
            assertEquals(1024L, results[0].bytes)
            assertFalse(results[1].valid)
            assertTrue(results[1].failure, results[1].failure?.contains("html") == true)
        } finally {
            server.shutdown()
        }
    }
}
