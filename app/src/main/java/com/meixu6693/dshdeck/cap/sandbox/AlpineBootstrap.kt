package com.meixu6693.dshdeck.cap.sandbox

import android.content.Context
import android.net.TrafficStats
import com.meixu6693.dshdeck.core.net.DownloadMirror
import com.meixu6693.dshdeck.core.net.NetProxy
import com.meixu6693.dshdeck.core.sandbox.AppineEnvironment
import com.meixu6693.dshdeck.core.sandbox.AppineRuntime
import com.meixu6693.dshdeck.harness.DshInstall
import com.meixu6693.dshdeck.settings.NetProxyStore
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request

/** Reads only the APK recipe. Never accepts a remote script, command line or mirror list. */
internal class AlpineBootstrap(private val context: Context) {
    private val recipe = RuntimeRecipe.parse(
        context.assets.open(BundledRuntime.ASSET).bufferedReader().use { it.readText() },
    )
    private val mirrors get() = recipe.mirrors
    private val packages get() = recipe.packages
    private val state = SandboxState.get(context)
    private val part = File(SandboxDirs(context).root, "alpine-${BundledRuntime.SHA256}.part")
    private val proxy get() = NetProxyStore.get(context).get()
    private var ranked: List<String>? = null
    private val userAgent: String by lazy {
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "Android"
        "Deck/$version"
    }

    suspend fun open(): InputStream {
        check(state.networkAllowed)
        val archive = AlpineArchive(part, BundledRuntime.BYTES, BundledRuntime.SHA256)
        var mirrorUsed: String? = null
        if (!archive.verified()) {
            val builder = OkHttpClient.Builder()
                .protocols(listOf(Protocol.HTTP_1_1))
                .followSslRedirects(false)
                .connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
                .callTimeout(180, TimeUnit.SECONDS)
            val client = if (proxy.isBlank()) builder.build() else NetProxy.shared.client(builder)
            val path = recipe.path
            for (mirror in orderedMirrors()) {
                currentCoroutineContext().ensureActive()
                check(state.networkAllowed)
                mirrorUsed = mirror
                val request = Request.Builder().url("$mirror/$path")
                    .header("User-Agent", userAgent)
                    .header("Accept-Encoding", "identity")
                if (part.length() > 0) request.header("Range", "bytes=${part.length()}-")
                try {
                    reportRootfs(mirror, part.length())
                    android.util.Log.i("DeckStart", "alpine mirror=" + hostOf(mirror))
                    client.newCall(request.build()).execute().use { response ->
                        archive.receive(response.code, response.header("Content-Range"),
                            checkNotNull(response.body).byteStream()) { received ->
                            reportRootfs(mirror, received)
                        }
                    }
                    break
                } catch (e: IOException) {
                    if (mirror == orderedMirrors().last()) throw e
                }
            }
        }
        currentCoroutineContext().ensureActive()
        if (mirrorUsed == null) {
            RuntimePreparer.report(RuntimeProgress(percent = 10))
        } else {
            reportRootfs(mirrorUsed, part.length())
        }
        return part.inputStream()
    }

    suspend fun initialize(store: File) {
        val guest = AppineRuntime()
        try {
            val dns = AndroidSandbox(context, state).harnessDns().joinToString("") { "nameserver $it\n" }
            guest.writeFile(store, "/etc/resolv.conf", dns.encodeToByteArray(), 420)
            guest.writeFile(store, "/etc/target/.deck", byteArrayOf(), 420)
            val script = context.assets.open(BundledRuntime.SCRIPT).use { it.readBytes() }
            guest.writeFile(store, "/opt/deck/init.sh", script, 420)
            for (mirror in orderedMirrors()) {
                currentCoroutineContext().ensureActive()
                check(state.networkAllowed)
                val host = hostOf(mirror)
                android.util.Log.i("DeckStart", "alpine mirror=" + host)
                val done = AtomicInteger(0)
                val total = AtomicInteger(0)
                val rxStart = TrafficStats.getUidRxBytes(android.os.Process.myUid())
                fun publish(percent: Int? = null) {
                    val d = done.get()
                    val t = total.get()
                    val now = TrafficStats.getUidRxBytes(android.os.Process.myUid())
                    val received = if (rxStart >= 0 && now >= rxStart) now - rxStart else null
                    RuntimePreparer.report(
                        RuntimeProgress(
                            percent = percent ?: if (t > 0) 10 + 70 * d / t else null,
                            mirror = host,
                            receivedBytes = received,
                            packagesDone = d.takeIf { t > 0 },
                            packagesTotal = t.takeIf { t > 0 },
                        ),
                    )
                }
                val env = AppineEnvironment.base(network = true, proxy = DshInstall.proxy(proxy, mirror))
                publish()
                val result = coroutineScope {
                    val sampler = launch {
                        while (isActive) {
                            delay(500)
                            publish()
                        }
                    }
                    try {
                        guest.run(store, listOf("/bin/sh", "/opt/deck/init.sh", mirror) + packages,
                            "/", env, 900_000) { line ->
                            PACKAGE_PROGRESS.find(line)?.let { match ->
                                val d = match.groupValues[1].toIntOrNull()
                                val t = match.groupValues[2].toIntOrNull()
                                if (d != null && t != null && t > 0) {
                                    done.set(d)
                                    total.set(t)
                                    publish()
                                }
                            }
                        }
                    } finally {
                        sampler.cancel()
                    }
                }
                val output = result.output.decodeToString()
                if (result.exitCode == 0 && "DECK_ALPINE_OK" in output) {
                    publish(percent = 80)
                    part.delete()
                    return
                }
                // Never include proxy URLs or raw console output in the report.
                val lower = output.lowercase()
                val reason = when {
                    result.exitCode == 124 || result.timedOut -> "timeout"
                    "certificate verify failed" in lower || "certificate has expired" in lower -> "TLS certificate"
                    "temporary error" in lower -> "network"
                    "no such package" in output -> "package index"
                    "DECK_BWRAP_MISSING" in output -> "bubblewrap missing"
                    "DECK_BWRAP_UNAVAILABLE" in output -> "bubblewrap unavailable"
                    "DECK_APK_INSTALLED" in output -> "tools"
                    "DECK_APK_START" in output -> "apk"
                    else -> "shell"
                }
                val failure = "Alpine $reason (exit ${result.exitCode})"
                android.util.Log.w("DeckStart", failure)
                val retryable = result.exitCode == 65 || result.exitCode == 124 || result.timedOut
                if (!retryable || mirror == orderedMirrors().last()) throw IOException(failure)
            }
        } finally {
            guest.shutdownAll()
        }
    }

    private fun hostOf(mirror: String): String = URI(mirror).host ?: mirror

    private suspend fun orderedMirrors(): List<String> {
        ranked?.let { return it }
        currentCoroutineContext().ensureActive()
        val builder = OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .followSslRedirects(false)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
        val probeClient = if (proxy.isBlank()) builder.build() else NetProxy.shared.client(builder)
        val probes = DownloadMirror.probe(probeClient, mirrors, recipe.path, userAgent = userAgent)
        for (probe in probes) {
            android.util.Log.i(
                "DeckStart",
                "alpine probe mirror=${hostOf(probe.mirror)} bytes=${probe.bytes} ms=${probe.millis} " +
                    "code=${probe.code} error=${probe.error}",
            )
        }
        return DownloadMirror.ranked(probes).ifEmpty { mirrors }.also { ranked = it }
    }

    private fun reportRootfs(mirror: String, received: Long) {
        val total = BundledRuntime.BYTES.coerceAtLeast(1)
        val percent = 5 + ((received.coerceIn(0, total).toDouble() / total) * 5).toInt()
        RuntimePreparer.report(
            RuntimeProgress(
                percent = percent,
                mirror = hostOf(mirror),
                receivedBytes = received,
            ),
        )
    }

    private companion object {
        val PACKAGE_PROGRESS = Regex("""\(\s*(\d+)\s*/\s*(\d+)\)\s+(?:Downloading|Installing|Upgrading|Replacing)\b""")
    }
}
