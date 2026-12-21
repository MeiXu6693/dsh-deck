package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.core.sandbox.AppineEnvironment
import com.meixu6693.dshdeck.core.sandbox.AppineRuntime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File

/** Result category reported by the same Bubblewrap probe used by the DSH Linux backend. */
internal enum class BwrapProbeStatus { Available, Missing, TimedOut, Rejected, Unknown }

internal data class BwrapProbeResult(
    val status: BwrapProbeStatus,
    val exitCode: Int,
    val elapsedMs: Long,
    val errorCode: String? = null,
)

/**
 * Probe the Appine guest's Bubblewrap mount profile without changing the store.
 *
 * The argument list and five-second policy mirror DSH's Linux backend so installation
 * checks, diagnostics and tests cannot silently drift apart.
 */
internal object AppineSandboxProbe {
    const val READ_ONLY_TIMEOUT_MS = 5_000L
    private const val OUTER_TIMEOUT_SLACK_MS = 15_000L
    private const val MARKER = "CUA_SANDBOX_PROBE "

    val READ_ONLY_ARGS: List<String> = listOf(
        "--ro-bind", "/", "/", "--dev", "/dev", "--unshare-pid", "--proc", "/proc",
        "--die-with-parent", "--", "true",
    )

    private fun script(timeoutMs: Long): String {
        val args = READ_ONLY_ARGS.joinToString(",", "[", "]") { "\"${it.replace("\"", "\\\"")}\"" }
        return """
            const { spawnSync } = require('node:child_process');
            const started = Date.now();
            const result = spawnSync('bwrap', $args, { timeout: $timeoutMs, stdio: 'ignore' });
            console.log('$MARKER' + JSON.stringify({
              status: result.status,
              signal: result.signal,
              error: result.error ? result.error.code : null,
              elapsedMs: Date.now() - started
            }));
            process.exit(result.status === 0 ? 0 : 1);
        """.trimIndent()
    }

    suspend fun probe(
        store: File,
        runtime: AppineRuntime = SharedAppineRuntime,
        timeoutMs: Long = READ_ONLY_TIMEOUT_MS,
    ): BwrapProbeResult {
        val outerTimeout = timeoutMs.coerceAtLeast(1) + OUTER_TIMEOUT_SLACK_MS
        val outcome = runtime.run(
            store,
            listOf("/usr/bin/node", "-e", script(timeoutMs.coerceAtLeast(1))),
            "/",
            AppineEnvironment.base(network = false),
            outerTimeout,
        )
        if (outcome.timedOut) {
            return BwrapProbeResult(BwrapProbeStatus.TimedOut, outcome.exitCode, outcome.durationMs)
        }
        val output = String(outcome.output, Charsets.UTF_8).replace("\r", "")
        val line = output.lineSequence().lastOrNull { it.startsWith(MARKER) } ?: return BwrapProbeResult(
            BwrapProbeStatus.Unknown, outcome.exitCode, outcome.durationMs,
        )
        val json = runCatching { Json.parseToJsonElement(line.removePrefix(MARKER).trim()).jsonObject }.getOrNull()
            ?: return BwrapProbeResult(BwrapProbeStatus.Unknown, outcome.exitCode, outcome.durationMs)
        val status = runCatching { json["status"]?.jsonPrimitive?.intOrNull }.getOrNull()
        val errorCode = runCatching {
            json["error"]?.jsonPrimitive?.takeIf { it.isString }?.content
        }.getOrNull()?.takeIf { it.isNotBlank() }
        val elapsed = runCatching { json["elapsedMs"]?.jsonPrimitive?.longOrNull }.getOrNull() ?: outcome.durationMs
        val state = when {
            errorCode == "ENOENT" -> BwrapProbeStatus.Missing
            errorCode == "ETIMEDOUT" -> BwrapProbeStatus.TimedOut
            status == 0 -> BwrapProbeStatus.Available
            status != null -> BwrapProbeStatus.Rejected
            errorCode != null -> BwrapProbeStatus.Unknown
            else -> BwrapProbeStatus.Unknown
        }
        return BwrapProbeResult(state, status ?: outcome.exitCode, elapsed, errorCode)
    }
}
