package com.meixu6693.dshdeck.cap.sandbox

import android.content.Context
import android.util.Log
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
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request

internal class RuntimeDownloadFailure(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Reads only the APK recipe. Never accepts a remote script, command line or mirror list. */
internal class DebianBootstrap(private val context: Context) {
    private companion object {
        const val TAG = "DeckStart"
        const val APT_BUDGET_MS = 1_800_000L
    }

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
                Log.i(TAG, "debian $label download start host=$host attempt=$attempt partial=${target.length()}")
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
                Log.i(TAG, "debian $label downloaded bytes=${target.length()} elapsedMs=$elapsed")
                return download
            } catch (failure: IOException) {
                last = failure
                Log.w(TAG, "debian $label download attempt=$attempt failed: ${failure.javaClass.simpleName}")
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
                Log.i(TAG, "probe $label host=${hostOf(it.mirror)} bytes=${it.bytes} ms=${it.millis} code=${it.code}")
            }
        }

    private fun probeClient(): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
        // Keep system-proxy fallback when the app proxy is unset, matching the guest environment.
        return if (proxy.isBlank()) builder.build() else NetProxy.shared.client(builder)
    }

    private suspend fun probeIndexes(client: OkHttpClient): List<String> {
        Log.i(TAG, "apt stage-start stage=INDEX action=probe attempt=1")
        RuntimePreparer.report(RuntimeProgress(stage = RuntimeStage.INDEX, attempt = 1))
        val begin = System.nanoTime()
        val results = coroutineScope {
            val main = async {
                probe(client, mirrors, "debian/dists/trixie/main/binary-arm64/Packages.xz", "apt")
            }
            val security = async {
                probe(client, mirrors, "debian-security/dists/trixie-security/InRelease", "security")
            }
            main.await().associateBy { it.mirror } to security.await().associateBy { it.mirror }
        }
        val main = results.first
        val security = results.second
        val scores = mirrors.mapIndexed { index, mirror ->
            val packages = main[mirror]
            val release = security[mirror]
            val valid = packages != null && release != null &&
                packages.bytes > 0 && release.bytes > 0 &&
                packages.error == null && release.error == null &&
                (packages.code == 200 || packages.code == 206) &&
                (release.code == 200 || release.code == 206)
            val score = if (valid) minOf(packages!!.rate, release!!.rate * 6) else 0.0
            IndexScore(mirror, valid, score, index)
        }
        val ranked = scores.sortedWith(
            compareByDescending<IndexScore> { it.valid }
                .thenByDescending { it.score }
                .thenBy { it.index },
        ).map { it.mirror }
        val elapsed = (System.nanoTime() - begin) / 1_000_000
        Log.i(TAG, "apt index order hosts=${ranked.joinToString(",") { hostOf(it) }}")
        Log.i(TAG, "apt stage-end stage=INDEX action=probe result=ok elapsedMs=$elapsed")
        return ranked
    }

    private data class IndexScore(
        val mirror: String,
        val valid: Boolean,
        val score: Double,
        val index: Int,
    )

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
        Log.i(TAG, "debian node delivered path=$guestPath bytes=${bytes.size} elapsedMs=$delivered")

        val aptStarted = System.nanoTime()
        val deadline = aptStarted + APT_BUDGET_MS * 1_000_000L
        fun remaining(): Long = (deadline - System.nanoTime()) / 1_000_000L
        val probe = probeClient()
        val indexOrder = probeIndexes(probe)

        var sample: AptPackageSample? = null
        suspend fun runPhase(
            phase: String,
            stage: RuntimeStage,
            order: List<String>,
            attempt: Int = 1,
            canSwitch: Boolean = false,
            reason: String? = null,
        ): String? {
            currentCoroutineContext().ensureActive()
            val online = phase != "finish"
            if (online) check(state.networkAllowed)
            val env = if (online) AppineEnvironment.base(network = true, proxy = DshInstall.proxy(proxy, order.first()))
                else AppineEnvironment.base(network = false)
            val args = listOf(
                "/bin/sh", "/opt/deck/init.sh", phase, if (canSwitch) "1" else "0",
                guestPath, node.sha256, node.version, BundledRuntime.NODE_ABI.toString(), order.size.toString(),
            ) + order + packages
            val preferred = hostOf(order.first())
            val progress = AptProgress(phase)
            fun report() = RuntimePreparer.report(RuntimeProgress(
                stage = if (progress.verifying) RuntimeStage.VERIFY else stage,
                mirror = preferred.takeIf { online },
                attempt = attempt.takeIf { online },
                percent = progress.percent,
                bytesPerSecond = progress.rate,
                retryReason = reason.takeIf { progress.percent == null },
            ))
            val budget = remaining()
            if (budget <= 0) throw RuntimeDownloadFailure("Debian initialization timed out")
            report()
            Log.i(TAG, "apt start phase=$phase preferred=$preferred attempt=$attempt")
            val outcome = guest.run(store, args, "/", env, budget) { line ->
                if (phase == "index" && line.startsWith("DECK_APT_SAMPLE ")) sample = AptMirrorProbe.sample(line)
                progress.accept(line)
                if (line.startsWith("DECK_APT_RATE ")) {
                    Log.i(TAG, "apt rate preferred=$preferred attempt=$attempt estimatedBps=${progress.rate}")
                }
                report()
            }
            val code = outcome.exitCode
            Log.i(TAG, "apt end phase=$phase exit=$code reason=${progress.failure ?: progress.retry} elapsedMs=${outcome.durationMs}")
            if (outcome.timedOut) {
                if (online) throw RuntimeDownloadFailure("Debian $phase timed out")
                throw IOException("Debian offline installation timed out")
            }
            if (code == 0 && progress.complete) return null
            if (code == 75 && canSwitch && progress.retry != null) return progress.retry
            if (online && (progress.failure == "network" || progress.retry != null)) {
                throw RuntimeDownloadFailure("Debian $phase failed: ${progress.failure ?: progress.retry}")
            }
            if (progress.failure != null) throw IOException("Debian $phase failed: ${progress.failure}")
            if (code == 0) throw IOException("Incomplete Debian $phase")
            throw initFailure(code, false)
        }

        runPhase("index", RuntimeStage.INDEX, indexOrder)
        currentCoroutineContext().ensureActive()
        check(state.networkAllowed)
        RuntimePreparer.report(RuntimeProgress(stage = RuntimeStage.PROBE))
        val ranked = sample?.let {
            val results = AptMirrorProbe.probePackages(probe, indexOrder, it, AptProbeBudget(), userAgent)
            AptDownloadPolicy.rank(results.map { result ->
                Log.i(TAG, "apt probe host=${hostOf(result.mirror)} bytes=${result.bytes} ms=${result.millis} valid=${result.valid}")
                AptMirrorSample(result.mirror, result.bytes, result.millis, result.valid)
            })
        } ?: indexOrder
        val rounds = AptDownloadPolicy.rounds(ranked)
        var reason: String? = null
        for ((index, order) in rounds.withIndex()) {
            reason = runPhase("fetch", RuntimeStage.FETCH, order, index + 1, index < rounds.lastIndex, reason)
            if (reason == null) {
                runPhase("finish", RuntimeStage.UNPACK, order)
                return
            }
        }
        throw RuntimeDownloadFailure("Debian download sources exhausted")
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
            val began = System.nanoTime()
            initializeDebian(store, guest)
            val elapsed = (System.nanoTime() - began) / 1_000_000
            nodeCleanup()
            Log.i(TAG, "debian init ok elapsedMs=$elapsed")
        } finally {
            guest.shutdownAll()
        }
    }

    private fun nodeCleanup() {
        val node = recipe.nodeDist
        File(dirs.root, "node-${node.sha256}.part").delete()
        archives.values.forEach { it.file.delete() }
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
