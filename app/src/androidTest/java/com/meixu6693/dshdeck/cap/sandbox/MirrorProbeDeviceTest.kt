package com.meixu6693.dshdeck.cap.sandbox

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.meixu6693.dshdeck.core.net.DownloadMirror
import com.meixu6693.dshdeck.core.sandbox.GuestEnvironment
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Use the same signed NAR and mirror candidates as the Janux bootstrap. */
@RunWith(AndroidJUnit4::class)
class MirrorProbeDeviceTest {
    @Test fun guestEnvironmentDoesNotOverrideUserRegistryOrProxy() {
        val env = GuestEnvironment.base(network = true)
        assertFalse(env.containsKey("npm_config_registry"))
        assertFalse(env.keys.any { it.lowercase() in setOf("http_proxy", "https_proxy", "all_proxy") })
    }

    @Test fun probesSignedJanuxMirrorsOverHttp11() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val closure = JanuxClosure(context.assets.open(BundledRuntime.ASSET).bufferedReader().use { it.readText() })
        val sample = closure.items.maxBy { it.bytes }
        val mirrors = sample.sources
        assertTrue(mirrors.isNotEmpty() && mirrors.all { it.endsWith("/" + sample.url) })
        val client = OkHttpClient.Builder().protocols(listOf(Protocol.HTTP_1_1)).followSslRedirects(false).build()
        val probes = DownloadMirror.probe(
            client, mirrors, "", sampleBytes = 256 * 1024, expectedSize = sample.bytes, userAgent = "Deck/Janux",
        )
        assertEquals(mirrors.toSet(), DownloadMirror.ranked(probes).toSet())
        assertTrue("no valid mirror response", probes.any { it.error == null && it.bytes > 0 })
    }
}
