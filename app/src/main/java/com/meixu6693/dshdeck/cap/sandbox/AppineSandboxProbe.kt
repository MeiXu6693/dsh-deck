package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.core.sandbox.GuestEnvironment
import com.meixu6693.dshdeck.core.sandbox.GuestRuntime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.IOException

/** Result category reported by the same Bubblewrap probe used by the DSH Linux backend. */
internal enum class BwrapProbeStatus { Available, Missing, TimedOut, Rejected, Unknown }

internal data class BwrapProbeResult(
    val status: BwrapProbeStatus,
    val exitCode: Int,
    val elapsedMs: Long,
    val errorCode: String? = null,
)

/**
 * Probe the guest's Bubblewrap mount profile without changing the store.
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
        val io = if (BundledRuntime.backend == GuestBackend.Janux) "['ignore','ignore','pipe']" else "'ignore'"
        return """
            const { spawnSync } = require('node:child_process');
            const started = Date.now();
            const result = spawnSync('bwrap', $args, { timeout: $timeoutMs, stdio: $io });
            // Report only static terms, never guest paths, argv or arbitrary stderr.
            let detail = null;
            if (result.status && result.stderr) {
              const text = result.stderr.toString().toLowerCase();
              const known = [
                'permission denied', 'operation not permitted', 'function not implemented', 'file exists',
                'read-only file system', 'no such file', 'invalid argument', 'not a directory', 'too long',
                'mount table', 'bind mount', 'source', 'remount', 'pivot_root', 'newroot', 'oldroot',
                '/dev/shm', '/dev/pts', '/dev/tty', '/dev/full', '/dev/null', '/dev/', '/proc/', '/sys/',
                'overflowuid', 'overflowgid', 'uid map', 'gid map', 'namespace', 'capabilit', 'capget',
                'seccomp', 'execvp', 'chdir', 'tmpfs', 'creating', 'symlink', 'clone', 'prctl', 'fork'
              ];
              detail = known.filter(term => text.includes(term)).slice(0, 8).join(', ') || 'unclassified';
            }
            console.log('$MARKER' + JSON.stringify({
              status: result.status,
              signal: result.signal,
              error: result.error ? result.error.code : detail,
              elapsedMs: Date.now() - started
            }));
            process.exit(result.status === 0 ? 0 : 1);
        """.trimIndent()
    }

    /** The candidate has no user workspace yet. Require repeatable isolation before activation. */
    suspend fun checkJanuxMounts(store: File, runtime: GuestRuntime) {
        val prefix = listOf("/usr/bin/bwrap") + READ_ONLY_ARGS.dropLast(2)
        val checks = listOf(
            "private shm" to (prefix + listOf("--", "/bin/sh", "-ec", """
                test ! -e /dev/full
                test ! -e /dev/tty
                test ! -e /dev/shm/deck-probe
                echo first >/dev/shm/deck-probe
                test -s /dev/shm/deck-probe
                if touch /workspace/.deck-readonly; then exit 1; fi
            """.trimIndent())),
            "workspace" to (prefix + listOf("--bind", "/workspace", "/workspace", "--", "/bin/sh", "-ec", """
                test ! -e /dev/shm/deck-probe
                echo second >/dev/shm/deck-probe
                if touch /etc/.deck-readonly; then exit 1; fi
                echo ok >/workspace/.deck-writable
                test -s /workspace/.deck-writable
                rm /workspace/.deck-writable
            """.trimIndent())),
        )
        for ((name, argv) in checks) {
            val run = runtime.run(store, argv, "/", GuestEnvironment.base(network = false), 15_000)
            if (run.timedOut || run.exitCode != 0) {
                throw IOException("Janux Bubblewrap $name check failed (exit ${run.exitCode})")
            }
        }
    }

    suspend fun probe(
        store: File,
        runtime: GuestRuntime = SharedGuestRuntime,
        timeoutMs: Long = READ_ONLY_TIMEOUT_MS,
    ): BwrapProbeResult {
        val outerTimeout = timeoutMs.coerceAtLeast(1) + OUTER_TIMEOUT_SLACK_MS
        val outcome = runtime.run(
            store,
            listOf("/usr/bin/node", "-e", script(timeoutMs.coerceAtLeast(1))),
            "/",
            GuestEnvironment.base(network = false),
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
