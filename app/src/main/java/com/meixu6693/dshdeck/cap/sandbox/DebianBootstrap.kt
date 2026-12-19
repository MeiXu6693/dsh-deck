package com.meixu6693.dshdeck.cap.sandbox

import android.content.Context
import android.net.TrafficStats
import android.os.Process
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request

internal class RuntimeDownloadFailure(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Reads only the APK recipe. Never accepts a remote script, command line or mirror list. */
internal class DebianBootstrap(private val context: Context) {
    private val recipe = RuntimeRecipe.parse(
        context.assets.open(BundledRuntime.ASSET).bufferedReader().use { it.readText() },
    )
    private val mirrors get() = recipe.mirrors
    private val packages get() = recipe.packages
    private val state = SandboxState.get(context)
    private val dirs = SandboxDirs(context)
    val alternate get() = recipe.swr
    private val archives = listOf(recipe.upstream, recipe.swr).associateWith { pin ->
        Download(File(dirs.root, "debian-${pin.sha256}.part"), pin.bytes, pin.sha256)
    }

    private class Download(val file: File, val size: Long, sha256: String) {
        val archive = RuntimeArchive(file, size, sha256)
    }

    private val proxy get() = NetProxyStore.get(context).get()
    private val userAgent: String by lazy {
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "Android"
        "Deck/$version"
    }

    suspend fun open(): InputStream {
        check(state.networkAllowed)
        dirs.root.mkdirs()
        // The two gzip streams contain the same tar. Never append a range from one to the other.
        val selected = archives.values.firstOrNull { it.archive.verified() } ?: downloadFixed(
            recipe.rootfsUrls.associateWith { archives.getValue(recipe.rootfsArchive(it)) }, "rootfs", 5, 10,
        )
        currentCoroutineContext().ensureActive()
        RuntimePreparer.report(RuntimeProgress(percent = 10))
        return selected.file.inputStream()
    }

    /** Download one pinned HTTPS input with resume and digest verification. */
    private suspend fun downloadFixed(
        sources: Map<String, Download>,
        label: String,
        percentStart: Int,
        percentEnd: Int,
    ): Download {
        val started = System.nanoTime()
        val builder = OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .followSslRedirects(false)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(600, TimeUnit.SECONDS)
        val base = if (proxy.isBlank()) builder.build() else NetProxy.shared.client(builder)
        val client = if (label == "rootfs") DebianRegistry.client(base, recipe) else base
        val ordered = DownloadMirror.ranked(probe(client, sources.keys.toList(), "", label))
        var last: IOException? = null
        for ((index, url) in (ordered + ordered.first()).withIndex()) {
            val download = sources.getValue(url)
            val target = download.file
            val attempt = index + 1
            val host = hostOf(url)
            currentCoroutineContext().ensureActive()
            check(state.networkAllowed)
            val request = Request.Builder().url(url)
                .header("User-Agent", userAgent)
                .header("Accept-Encoding", "identity")
            if (target.length() > 0) request.header("Range", "bytes=${target.length()}-")
            val initial = target.length()
            val begin = System.nanoTime()
            try {
                android.util.Log.i("DeckStart", "debian $label download start host=$host attempt=$attempt partial=${target.length()}")
                reportFixed(host, target.length(), download.size, percentStart, percentEnd)
                client.newCall(request.build()).execute().use { response ->
                    val offset = if (response.code == 206) initial else 0L
                    download.archive.receive(response.code, response.header("Content-Range"),
                        checkNotNull(response.body).byteStream()) { received ->
                        val elapsed = (System.nanoTime() - begin) / 1_000_000
                        if (received < download.size && index < ordered.size && elapsed > 15_000 &&
                            (received - offset) * 1000 < 64 * 1024 * elapsed
                        ) throw IOException("Mirror too slow")
                        reportFixed(host, received, download.size, percentStart, percentEnd)
                    }
                }
                val elapsed = (System.nanoTime() - begin) / 1_000_000
                android.util.Log.i("DeckStart", "debian $label downloaded bytes=${target.length()} elapsedMs=$elapsed")
                return download
            } catch (failure: IOException) {
                last = failure
                android.util.Log.w("DeckStart", "debian $label download attempt=$attempt failed: ${failure.javaClass.simpleName}")
                if (index == ordered.size) break
                delay(200)
            }
        }
        val elapsed = (System.nanoTime() - started) / 1_000_000
        throw RuntimeDownloadFailure("Debian $label download failed after retries (${elapsed}ms)", last)
    }

    private suspend fun probe(client: OkHttpClient, bases: List<String>, path: String, label: String) =
        DownloadMirror.probe(
            client.newBuilder().callTimeout(5, TimeUnit.SECONDS).build(),
            bases, path, sampleBytes = 256 * 1024, timeoutMs = 5500, userAgent = userAgent,
        ).also { results ->
            results.forEach {
                android.util.Log.i("DeckStart", "probe $label host=${hostOf(it.mirror)} bytes=${it.bytes} ms=${it.millis} code=${it.code}")
            }
        }

    private suspend fun aptMirrors(): List<String> = coroutineScope {
        val builder = OkHttpClient.Builder().followSslRedirects(false)
        val client = if (proxy.isBlank()) builder.build() else NetProxy.shared.client(builder)
        val main = async { probe(client, mirrors, "debian/dists/trixie/main/binary-arm64/Packages.xz", "apt") }
        val security = async { probe(client, mirrors, "debian-security/dists/trixie-security/InRelease", "security") }
        val scores = main.await().zip(security.await()).map { (packages, release) ->
            val score = if (packages.bytes > 0 && release.bytes > 0) {
                minOf(packages.rate, release.rate * 6)
            } else 0.0
            packages.mirror to score
        }
        scores.sortedByDescending { it.second }.map { it.first }
    }

    private fun reportFixed(host: String, received: Long, total: Long, start: Int, end: Int) {
        val percent = start + ((received.coerceIn(0, total).toDouble() / total) * (end - start)).toInt()
        RuntimePreparer.report(
            RuntimeProgress(percent = percent, mirror = host, receivedBytes = received),
        )
    }

    suspend fun initialize(store: File) {
        val guest = AppineRuntime()
        try {
            val dns = AndroidSandbox(context, state).harnessDns().joinToString("") { "nameserver $it\n" }
            guest.writeFile(store, "/etc/resolv.conf", dns.encodeToByteArray(), 420)
            guest.writeFile(store, "/etc/target/.deck", byteArrayOf(), 420)
            val script = context.assets.open(BundledRuntime.SCRIPT).use { it.readBytes() }
            guest.writeFile(store, "/opt/deck/init.sh", script, 420)
            guest.writeFile(store, "/opt/deck/bootstrap-ca.pem", systemTrustPem(), 420)
            initializeDebian(store, guest)
        } finally {
            guest.shutdownAll()
        }
    }

    private suspend fun initializeDebian(store: File, guest: AppineRuntime) {
        val node = recipe.nodeDist
        dirs.root.mkdirs()
        val nodePart = File(dirs.root, "node-${node.sha256}.part")
        val download = Download(nodePart, node.bytes, node.sha256)
        if (!download.archive.verified()) {
            downloadFixed(recipe.nodeUrls.associateWith { download }, "node", 10, 35)
        }
        val bytes = nodePart.readBytes()
        check(bytes.size.toLong() == node.bytes) { "Node archive size changed before delivery" }
        val deliverStart = System.nanoTime()
        val guestPath = "/opt/deck/node-v${node.version}-linux-arm64.tar.xz"
        guest.writeFile(store, guestPath, bytes, 420)
        val delivered = (System.nanoTime() - deliverStart) / 1_000_000
        android.util.Log.i("DeckStart", "debian node delivered path=$guestPath bytes=${bytes.size} elapsedMs=$delivered")
        for (mirror in aptMirrors()) {
            currentCoroutineContext().ensureActive()
            check(state.networkAllowed)
            val env = AppineEnvironment.base(
                network = true,
                proxy = DshInstall.proxy(proxy, mirror),
            )
            val started = System.nanoTime()
            val result = coroutineScope {
                val stage = java.util.concurrent.atomic.AtomicInteger(35)
                val baseline = TrafficStats.getUidRxBytes(Process.myUid())
                val progress = launch(Dispatchers.IO) {
                    while (true) {
                        val rx = TrafficStats.getUidRxBytes(Process.myUid())
                        RuntimePreparer.report(RuntimeProgress(
                            percent = stage.get(), mirror = hostOf(mirror),
                            receivedBytes = if (baseline >= 0 && rx >= baseline) rx - baseline else null,
                        ))
                        delay(1000)
                    }
                }
                try {
                    guest.run(
                        store,
                        listOf(
                            "/bin/sh", "/opt/deck/init.sh", guestPath, node.sha256, node.version,
                            BundledRuntime.NODE_ABI.toString(), "$mirror/debian", "$mirror/debian-security",
                        ) + packages,
                        "/", env, 1_800_000,
                    ) { line ->
                        when (line.trim()) {
                            "DECK_APT_FETCH" -> stage.set(45)
                            "DECK_APT_UNPACK" -> stage.set(65)
                            "DECK_APT_INSTALLED" -> stage.set(75)
                        }
                    }
                } finally {
                    progress.cancel()
                }
            }
            val elapsed = (System.nanoTime() - started) / 1_000_000
            if (result.exitCode == 75 && !result.timedOut) {
                android.util.Log.w("DeckStart", "apt download failed host=${hostOf(mirror)}, switching mirror")
                continue
            }
            val output = result.output.decodeToString()
            if (result.exitCode == 0 && "DECK_DEBIAN_OK" in output && "DECK_BWRAP_OK" in output) {
                RuntimePreparer.report(RuntimeProgress(percent = 80, mirror = hostOf(mirror)))
                nodePart.delete()
                archives.values.forEach { it.file.delete() }
                android.util.Log.i("DeckStart", "debian init ok elapsedMs=$elapsed")
                return
            }
            throw initFailure(result.exitCode, result.timedOut)
        }
        throw RuntimeDownloadFailure("Debian package download failed on all mirrors")
    }

    private fun initFailure(code: Int, timedOut: Boolean): IOException {
        val reason = when (code) {
            64 -> "recipe"
            65 -> "apt"
            66 -> "tools"
            67 -> "unexpected package on PATH"
            68 -> "python modules"
            69 -> "bubblewrap missing"
            70 -> "bubblewrap unavailable"
            71 -> "node distribution"
            else -> if (timedOut) "timeout" else "shell"
        }
        return IOException("Debian init failed: $reason (exit ${code}, timeout=${timedOut})")
    }

    private fun hostOf(url: String): String = URI.create(url).host
}
