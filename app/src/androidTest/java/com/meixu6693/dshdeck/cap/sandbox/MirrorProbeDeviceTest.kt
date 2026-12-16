package com.meixu6693.dshdeck.cap.sandbox

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.meixu6693.dshdeck.core.sandbox.AppineEnvironment
import com.meixu6693.dshdeck.core.net.DownloadMirror
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Device check for the first-run mirror speed test. Does not require the runtime to be installed. */
@RunWith(AndroidJUnit4::class)
class MirrorProbeDeviceTest {
    @Test
    fun guestLoginShellExportsMirrorEnvironment() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val env = AppineEnvironment.base(home = "/root", network = false).toMutableMap()
        env.remove("npm_config_registry")
        val result = SharedAppineRuntime.run(
            SandboxDirs(context).rootfs,
            listOf(
                "/bin/sh", "-lc",
                "test -f /etc/profile.d/99-deck-mirrors.sh && unset npm_config_registry && " +
                    ". /etc/profile && printf 'MIRROR=%s\\n' \"\$npm_config_registry\"",
            ),
            "/", env, 30_000,
        )
        val output = result.output.decodeToString()
        assertTrue(output, result.exitCode == 0 && output.contains("MIRROR=https://registry.npmmirror.com"))
    }

    @Test
    fun probesMirrorsInParallelOverHttp11() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val recipe = RuntimeRecipe.parse(
            context.assets.open(BundledRuntime.ASSET).bufferedReader().use { it.readText() },
        )
        val mirrors = recipe.mirrors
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
            client, mirrors, recipe.path,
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
}
