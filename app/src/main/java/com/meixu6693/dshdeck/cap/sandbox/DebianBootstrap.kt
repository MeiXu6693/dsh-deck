package com.meixu6693.dshdeck.cap.sandbox

import android.content.Context
import android.util.Log
import com.meixu6693.dshdeck.core.net.DownloadMirror
import com.meixu6693.dshdeck.core.net.NetProxy
import com.meixu6693.dshdeck.core.sandbox.AppineCommandOutcome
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
        val PLAN_NAME = Regex("[A-Za-z0-9+._~:%-]+\\.deb")
        val PHASE_MARKERS = setOf(
            "DECK_APT_START",
            "DECK_APT_FETCH",
            "DECK_APT_DOWNLOADED",
            "DECK_APT_UNPACK",
            "DECK_APT_INSTALLED",
            "DECK_BWRAP_OK",
            "DECK_DEBIAN_OK",
        )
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

    private data class PhaseResult(
        val outcome: AppineCommandOutcome,
        val progress: AptProgress.State,
        val markers: Set<String>,
        val planLines: List<String>,
    )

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

    private fun runtimeFor(
        snapshot: AptProgress.State,
        host: String,
        attempt: Int,
        switchReason: String?,
    ): RuntimeProgress {
        val stage = snapshot.stage?.let { RuntimeStage.valueOf(it.name) }
        val total = snapshot.totalBytes
        val received = snapshot.receivedBytes
        val percent = if (snapshot.stage == AptProgress.Stage.FETCH && total != null &&
            total > 0 && received != null
        ) {
            ((received.toDouble() * 100.0) / total).toInt().coerceIn(0, 100)
        } else {
            null
        }
        val retry = snapshot.retryReason ?: if (stage == RuntimeStage.INDEX && attempt > 1) {
            switchReason
        } else {
            null
        }
        return RuntimeProgress(
            percent = percent,
            mirror = host,
            receivedBytes = received,
            packagesDone = snapshot.packagesDone,
            packagesTotal = snapshot.packagesTotal,
            stage = stage,
            totalBytes = total,
            bytesPerSecond = snapshot.bytesPerSecond,
            attempt = attempt,
            retryReason = retry,
        )
    }

    private suspend fun runPhase(
        guest: AppineRuntime,
        store: File,
        argv: List<String>,
        env: Map<String, String>,
        timeoutMs: Long,
        phase: String,
        host: String,
        attempt: Int,
        switchReason: String?,
    ): PhaseResult {
        val lock = Any()
        var progress = AptProgress.State()
        val markers = mutableSetOf<String>()
        val planLines = mutableListOf<String>()
        var lastStage: AptProgress.Stage? = null
        var stageStarted = 0L
        var lastRateLog = 0L
        var sawFetchStart = false
        val outcome = guest.run(store, argv, "/", env, timeoutMs.coerceAtLeast(1L)) { raw ->
            val line = raw.trimEnd('\r')
            var snapshot: AptProgress.State? = null
            synchronized(lock) {
                if (line in PHASE_MARKERS) {
                    markers += line
                } else if (line.startsWith("DECK_APT_PLAN ")) {
                    planLines += line
                } else {
                    val parsed = AptProgress.parseLine(line)
                    if (parsed != null) {
                        progress = AptProgress.reduce(progress, parsed)
                        snapshot = progress
                    }
                }
            }
            val current = snapshot ?: return@run
            RuntimePreparer.report(runtimeFor(current, host, attempt, switchReason))
            val now = System.nanoTime()
            val stage = current.stage
            if (stage != null && stage != lastStage) {
                if (lastStage != null) {
                    val stageElapsed = maxOf(1L, (now - stageStarted) / 1_000_000)
                    Log.i(
                        TAG,
                        "apt stage-end stage=${lastStage!!.name} host=$host attempt=$attempt " +
                            "result=progress elapsedMs=$stageElapsed",
                    )
                }
                lastStage = stage
                stageStarted = now
                Log.i(TAG, "apt stage-start stage=${stage.name} host=$host attempt=$attempt")
            }
            if (stage == AptProgress.Stage.FETCH && !sawFetchStart) {
                sawFetchStart = true
                Log.i(
                    TAG,
                    "apt fetch reuse host=$host attempt=$attempt bytes=${current.receivedBytes ?: -1} " +
                        "packages=${current.packagesDone ?: -1}/${current.packagesTotal ?: -1}",
                )
            }
            if (stage == AptProgress.Stage.FETCH && now - lastRateLog >= 10_000_000_000L) {
                lastRateLog = now
                Log.i(
                    TAG,
                    "apt rate host=$host attempt=$attempt bytes=${current.receivedBytes ?: -1}/" +
                        "${current.totalBytes ?: -1} packages=${current.packagesDone ?: -1}/" +
                        "${current.packagesTotal ?: -1} bytesPerSecond=${current.bytesPerSecond ?: -1}",
                )
            }
        }
        val elapsed = outcome.durationMs
        val final = synchronized(lock) {
            Triple(progress, markers.toSet(), planLines.toList())
        }
        val result = if (outcome.exitCode == 0 && !outcome.timedOut && final.first.failure == null) "ok" else "fail"
        Log.i(
            TAG,
            "apt stage-end phase=$phase stage=${final.first.stage?.name ?: "NONE"} host=$host " +
                "attempt=$attempt result=$result exit=${outcome.exitCode} timedOut=${outcome.timedOut} " +
                "elapsedMs=$elapsed",
        )
        return PhaseResult(outcome, final.first, final.second, final.third)
    }

    private fun parsePlan(lines: List<String>): List<AptPlanEntry> {
        if (lines.isEmpty()) throw IOException("Debian package plan is empty")
        val entries = mutableListOf<AptPlanEntry>()
        val names = mutableSetOf<String>()
        for (raw in lines) {
            val line = raw.trimEnd('\r')
            val parts = line.split(' ')
            if (parts.size != 4 || parts[0] != "DECK_APT_PLAN") {
                throw IOException("Malformed Debian package plan line")
            }
            val size = parts[1].toLongOrNull()?.takeIf { it > 0 }
                ?: throw IOException("Invalid Debian package size")
            val name = parts[2]
            val path = parts[3]
            if (!PLAN_NAME.matches(name) || !AptMirrorProbe.isTrustedPath(path) ||
                path.substringAfterLast('/') != name
            ) {
                throw IOException("Untrusted Debian package plan path")
            }
            if (!names.add(name)) throw IOException("Duplicate Debian package in plan")
            entries += AptPlanEntry(name, path, size)
        }
        return entries
    }

    private fun attemptReason(name: String?): AptAttemptReason? = when (name) {
        "slow" -> AptAttemptReason.SLOW
        "stalled" -> AptAttemptReason.STALLED
        "network" -> AptAttemptReason.NETWORK
        "integrity" -> AptAttemptReason.INTEGRITY
        "signature" -> AptAttemptReason.SIGNATURE
        "index" -> AptAttemptReason.INDEX
        "config", "disk", "install" -> AptAttemptReason.CONFIG
        else -> null
    }

    private fun attemptWire(reason: AptAttemptReason): String = when (reason) {
        AptAttemptReason.SLOW -> "slow"
        AptAttemptReason.STALLED -> "stalled"
        AptAttemptReason.NETWORK -> "network"
        AptAttemptReason.INTEGRITY -> "integrity"
        AptAttemptReason.SIGNATURE -> "signature"
        AptAttemptReason.INDEX -> "index"
        AptAttemptReason.CONFIG -> "config"
    }

    private fun planFailureReason(result: PhaseResult): AptAttemptReason {
        result.progress.retryReason?.let { attemptReason(it) }?.let { return it }
        result.progress.failure?.let { attemptReason(it) }?.let { return it }
        return when (result.outcome.exitCode) {
            75 -> AptAttemptReason.NETWORK
            65 -> AptAttemptReason.INDEX
            66, 67, 68, 69, 70, 71 -> AptAttemptReason.CONFIG
            else -> AptAttemptReason.INDEX
        }
    }

    private fun fetchFailureReason(result: PhaseResult): AptAttemptReason {
        result.progress.retryReason?.let { attemptReason(it) }?.let { return it }
        result.progress.failure?.let { attemptReason(it) }?.let { return it }
        return when (result.outcome.exitCode) {
            75 -> AptAttemptReason.NETWORK
            65 -> AptAttemptReason.CONFIG
            else -> AptAttemptReason.NETWORK
        }
    }

    private fun failureFor(reason: AptAttemptReason?): IOException = when (reason) {
        AptAttemptReason.SLOW ->
            RuntimeDownloadFailure("Debian package download failed: slow source (all sources exhausted)")
        AptAttemptReason.STALLED ->
            RuntimeDownloadFailure("Debian package download stalled (all sources exhausted)")
        AptAttemptReason.NETWORK ->
            RuntimeDownloadFailure("Debian package download failed: network error (all sources exhausted)")
        AptAttemptReason.INTEGRITY -> IOException("Debian package integrity verification failed")
        AptAttemptReason.SIGNATURE -> IOException("Debian package index signature verification failed")
        AptAttemptReason.INDEX -> IOException("Debian package index is unavailable")
        AptAttemptReason.CONFIG -> IOException("Debian package configuration failed")
        null -> IOException("Debian package installation failed")
    }

    private fun finishFailure(code: Int, reason: String?): IOException {
        if (code == 64 || code in 66..71) return initFailure(code, timedOut = false)
        val detail = when (reason) {
            "integrity" -> "package integrity verification failed"
            "signature" -> "package signature verification failed"
            "disk" -> "not enough disk space"
            "install" -> "offline package installation failed"
            else -> "offline package configuration failed"
        }
        return IOException("Debian offline installation failed: $detail (exit $code)")
    }

    private fun initArgs(
        phase: String,
        canSwitch: Boolean,
        guestNodePath: String,
        node: RuntimeRecipe.NodeDist,
        mirror: String,
    ): List<String> = listOf(
        "/bin/sh", "/opt/deck/init.sh", phase, if (canSwitch) "1" else "0",
        guestNodePath, node.sha256, node.version, BundledRuntime.NODE_ABI.toString(),
        "$mirror/debian", "$mirror/debian-security",
    ) + packages

    private fun networkEnv(mirror: String): Map<String, String> =
        AppineEnvironment.base(network = true, proxy = DshInstall.proxy(proxy, mirror))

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

        var currentPlan: List<AptPlanEntry>? = null
        var planMirror: String? = null
        val planFailures = linkedMapOf<String, AptAttemptReason>()
        var lastPlanFailure: AptAttemptReason? = null

        for (mirror in indexOrder) {
            if (remaining() <= 0) throw RuntimeDownloadFailure("Debian package index preparation timed out")
            currentCoroutineContext().ensureActive()
            check(state.networkAllowed)
            val host = hostOf(mirror)
            val begin = System.nanoTime()
            RuntimePreparer.report(RuntimeProgress(stage = RuntimeStage.INDEX, mirror = host, attempt = 1))
            Log.i(TAG, "apt stage-start stage=INDEX action=plan host=$host attempt=1")
            val result = runPhase(
                guest, store,
                initArgs("plan", false, guestPath, node, mirror),
                networkEnv(mirror), remaining(), "plan", host, 1, null,
            )
            val elapsed = (System.nanoTime() - begin) / 1_000_000
            val timedOut = result.outcome.timedOut || remaining() <= 0
            if (timedOut) {
                if (remaining() <= 0) throw RuntimeDownloadFailure("Debian package index preparation timed out")
                planFailures[mirror] = AptAttemptReason.NETWORK
                lastPlanFailure = AptAttemptReason.NETWORK
                Log.w(TAG, "apt plan fail host=$host attempt=1 reason=network exit=${result.outcome.exitCode} elapsedMs=$elapsed")
                continue
            }
            val planOk = result.outcome.exitCode == 0 && result.progress.failure == null &&
                "DECK_APT_START" in result.markers
            if (!planOk) {
                val reason = planFailureReason(result)
                planFailures[mirror] = reason
                lastPlanFailure = reason
                Log.w(
                    TAG,
                    "apt plan fail host=$host attempt=1 reason=${attemptWire(reason)} " +
                        "exit=${result.outcome.exitCode} elapsedMs=$elapsed",
                )
                continue
            }
            val parsed = try {
                parsePlan(result.planLines)
            } catch (failure: IOException) {
                throw IOException("Debian package plan is invalid: ${failure.message}", failure)
            }
            currentPlan = parsed
            planMirror = mirror
            Log.i(
                TAG,
                "apt plan ok host=$host attempt=1 packages=${parsed.size} " +
                    "bytes=${parsed.sumOf { it.bytes }} elapsedMs=$elapsed",
            )
            break
        }
        val initialPlan = currentPlan
        if (initialPlan == null) {
            val reason = lastPlanFailure
            if (reason == AptAttemptReason.NETWORK) {
                throw RuntimeDownloadFailure("Debian package index download failed on all mirrors")
            }
            throw failureFor(reason ?: AptAttemptReason.INDEX)
        }

        val sample = AptMirrorProbe.chooseSample(initialPlan)
        val probeBegin = System.nanoTime()
        RuntimePreparer.report(RuntimeProgress(stage = RuntimeStage.PROBE, attempt = 1))
        Log.i(TAG, "apt stage-start stage=PROBE action=package attempt=1")
        val probes = if (sample == null) {
            Log.w(TAG, "apt probe downgrade reason=sample-unavailable")
            emptyList()
        } else {
            AptMirrorProbe.probePackages(probe, recipe.mirrors, sample, AptProbeBudget(), userAgent)
        }
        for (result in probes) {
            Log.i(
                TAG,
                "apt package probe host=${hostOf(result.mirror)} status=${result.status} " +
                    "bytes=${result.bytes} elapsedMs=${result.millis} failure=${result.failure ?: "none"}",
            )
        }
        val probeElapsed = (System.nanoTime() - probeBegin) / 1_000_000
        Log.i(TAG, "apt stage-end stage=PROBE action=package result=ok elapsedMs=$probeElapsed")

        val validProbes = probes.filter { it.valid }
        if (validProbes.isEmpty()) Log.w(TAG, "apt probe downgrade reason=no-valid-sample")
        val probeRanked = AptDownloadPolicy.rank(
            probes.map { AptMirrorSample(it.mirror, it.bytes, it.millis, it.valid) },
        )
        val validRanked = probeRanked.filter { mirror ->
            mirror !in planFailures && validProbes.any { it.mirror == mirror }
        }
        val fallback = indexOrder.filter { it !in planFailures && it !in validRanked }
        val fetchOrder = (validRanked + fallback).distinct()
        if (fetchOrder.isEmpty()) throw IOException("Debian package sources are unavailable")
        Log.i(TAG, "apt fetch order hosts=${fetchOrder.joinToString(",") { hostOf(it) }}")

        val attempts = mutableListOf<AptAttempt>()
        var switched: String? = null
        var slowContinueGuard = false
        var decision: AptDecision = AptDownloadPolicy.nextMirror(attempts, fetchOrder, remaining())
        while (decision is AptDecision.Try) {
            val mirror = decision.mirror
            val attempt = decision.attempt
            val host = hostOf(mirror)
            if (remaining() <= 0) throw RuntimeDownloadFailure("Debian package initialization timed out")
            currentCoroutineContext().ensureActive()
            check(state.networkAllowed)

            if (mirror != planMirror) {
                planMirror = null
                val planBegin = System.nanoTime()
                RuntimePreparer.report(
                    RuntimeProgress(
                        stage = RuntimeStage.INDEX, mirror = host, attempt = attempt,
                        retryReason = if (attempt > 1) switched else null,
                    ),
                )
                Log.i(TAG, "apt stage-start stage=INDEX action=plan host=$host attempt=$attempt")
                val planResult = runPhase(
                    guest, store,
                    initArgs("plan", false, guestPath, node, mirror),
                    networkEnv(mirror), remaining(), "plan", host, attempt,
                    if (attempt > 1) switched else null,
                )
                val planElapsed = (System.nanoTime() - planBegin) / 1_000_000
                val planOk = planResult.outcome.exitCode == 0 && !planResult.outcome.timedOut &&
                    planResult.progress.failure == null && "DECK_APT_START" in planResult.markers
                if (!planOk) {
                    if (planResult.outcome.timedOut && remaining() <= 0) {
                        throw RuntimeDownloadFailure("Debian package index preparation timed out")
                    }
                    val reason = planFailureReason(planResult)
                    val failed = AptAttempt(mirror, reason, planElapsed)
                    Log.w(
                        TAG,
                        "apt plan fail host=$host attempt=$attempt reason=${attemptWire(reason)} " +
                            "exit=${planResult.outcome.exitCode} elapsedMs=$planElapsed",
                    )
                    val next = AptDownloadPolicy.nextMirror(attempts + failed, fetchOrder, remaining())
                    if (next is AptDecision.Try && next.mirror == mirror) {
                        // The same source has no replacement; do not loop on a failed plan.
                        throw failureFor(reason)
                    }
                    attempts += failed
                    switched = attemptWire(reason)
                    when (next) {
                        is AptDecision.Try -> {
                            Log.i(
                                TAG,
                                "apt switch from=$host to=${hostOf(next.mirror)} attempt=${next.attempt} " +
                                    "reason=${attemptWire(reason)}",
                            )
                            decision = next
                            slowContinueGuard = false
                        }
                        is AptDecision.BudgetExhausted ->
                            throw RuntimeDownloadFailure("Debian package initialization timed out")
                        else -> throw failureFor(reason)
                    }
                    continue
                }
                val parsed = try {
                    parsePlan(planResult.planLines)
                } catch (failure: IOException) {
                    throw IOException("Debian package plan is invalid: ${failure.message}", failure)
                }
                if (parsed != currentPlan) {
                    Log.i(
                        TAG,
                        "apt plan changed host=$host attempt=$attempt packages=${parsed.size} " +
                            "bytes=${parsed.sumOf { it.bytes }}",
                    )
                } else {
                    Log.i(
                        TAG,
                        "apt plan ok host=$host attempt=$attempt packages=${parsed.size} " +
                            "bytes=${parsed.sumOf { it.bytes }} elapsedMs=$planElapsed",
                    )
                }
                currentPlan = parsed
                planMirror = mirror
            }
            switched = null
            val hypothetical = attempts + AptAttempt(mirror, AptAttemptReason.SLOW)
            val canSwitch = !slowContinueGuard &&
                AptDownloadPolicy.nextMirror(hypothetical, fetchOrder, remaining()) is AptDecision.Try
            RuntimePreparer.report(
                RuntimeProgress(stage = RuntimeStage.FETCH, mirror = host, attempt = attempt),
            )
            val fetchBegin = System.nanoTime()
            val fetchResult = runPhase(
                guest, store,
                initArgs("fetch", canSwitch, guestPath, node, mirror),
                networkEnv(mirror), remaining(), "fetch", host, attempt, null,
            )
            val fetchElapsed = (System.nanoTime() - fetchBegin) / 1_000_000
            if (fetchResult.outcome.timedOut || remaining() <= 0) {
                throw RuntimeDownloadFailure("Debian package download timed out")
            }
            val fetched = fetchResult.outcome.exitCode == 0 && fetchResult.progress.failure == null &&
                "DECK_APT_DOWNLOADED" in fetchResult.markers
            if (fetched) {
                Log.i(
                    TAG,
                    "apt stage-end stage=FETCH host=$host attempt=$attempt result=ok elapsedMs=$fetchElapsed " +
                        "bytes=${fetchResult.progress.receivedBytes ?: -1} " +
                        "packages=${fetchResult.progress.packagesDone ?: -1}/${fetchResult.progress.packagesTotal ?: -1}",
                )
                val finishBegin = System.nanoTime()
                RuntimePreparer.report(
                    RuntimeProgress(stage = RuntimeStage.UNPACK, mirror = host, attempt = attempt),
                )
                Log.i(TAG, "apt stage-start stage=UNPACK host=$host attempt=$attempt")
                val finishResult = runPhase(
                    guest, store,
                    initArgs("finish", false, guestPath, node, mirror),
                    AppineEnvironment.base(network = false), remaining(), "finish", host, attempt, null,
                )
                val finishElapsed = (System.nanoTime() - finishBegin) / 1_000_000
                if (finishResult.outcome.timedOut) {
                    throw IOException("Debian offline installation timed out during unpack/self-check")
                }
                val installed = finishResult.outcome.exitCode == 0 &&
                    finishResult.progress.failure == null &&
                    "DECK_APT_UNPACK" in finishResult.markers &&
                    "DECK_APT_INSTALLED" in finishResult.markers &&
                    "DECK_BWRAP_OK" in finishResult.markers &&
                    "DECK_DEBIAN_OK" in finishResult.markers
                if (!installed) {
                    val reason = finishResult.progress.failure ?: "install"
                    Log.w(
                        TAG,
                        "apt stage-end stage=UNPACK/VERIFY host=$host attempt=$attempt result=fail " +
                            "reason=$reason exit=${finishResult.outcome.exitCode} elapsedMs=$finishElapsed",
                    )
                    throw finishFailure(finishResult.outcome.exitCode, reason)
                }
                Log.i(
                    TAG,
                    "apt stage-end stage=UNPACK/VERIFY host=$host attempt=$attempt result=ok " +
                        "elapsedMs=$finishElapsed",
                )
                RuntimePreparer.report(
                    RuntimeProgress(
                        stage = RuntimeStage.VERIFY, mirror = host, attempt = attempt,
                        packagesDone = finishResult.progress.packagesDone,
                        packagesTotal = finishResult.progress.packagesTotal,
                    ),
                )
                return
            }

            val reason = fetchFailureReason(fetchResult)
            val failed = AptAttempt(mirror, reason, fetchElapsed)
            val next = AptDownloadPolicy.nextMirror(attempts + failed, fetchOrder, remaining())
            if (next is AptDecision.ContinueSlow && !slowContinueGuard) {
                Log.w(
                    TAG,
                    "apt stage-end stage=FETCH host=$host attempt=$attempt result=slow elapsedMs=$fetchElapsed",
                )
                Log.i(TAG, "apt fetch continue-slow host=$host attempt=$attempt reason=${attemptWire(reason)}")
                slowContinueGuard = true
                switched = attemptWire(reason)
                decision = AptDecision.Try(mirror, attempt)
                continue
            }
            Log.w(
                TAG,
                "apt stage-end stage=FETCH host=$host attempt=$attempt result=fail " +
                    "reason=${attemptWire(reason)} exit=${fetchResult.outcome.exitCode} elapsedMs=$fetchElapsed",
            )
            when (next) {
                is AptDecision.Try -> {
                    attempts += failed
                    switched = attemptWire(reason)
                    slowContinueGuard = false
                    Log.i(
                        TAG,
                        "apt switch from=$host to=${hostOf(next.mirror)} attempt=${next.attempt} " +
                            "reason=${attemptWire(reason)}",
                    )
                    decision = next
                }
                is AptDecision.ContinueSlow -> throw failureFor(AptAttemptReason.SLOW)
                is AptDecision.BudgetExhausted ->
                    throw RuntimeDownloadFailure("Debian package download timed out")
                is AptDecision.Exhausted -> throw failureFor(reason)
            }
        }
        if (decision is AptDecision.BudgetExhausted) {
            throw RuntimeDownloadFailure("Debian package initialization timed out")
        }
        throw failureFor(AptAttemptReason.NETWORK)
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
