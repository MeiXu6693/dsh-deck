package com.meixu6693.dshdeck.remote

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The badge describes the Host. It grants no phone access and never settles a turn. */
internal class RemoteHostState(
    private val scope: CoroutineScope,
    private val showActivity: (Boolean) -> Unit,
    private val runningSessions: (suspend () -> Boolean?)?,
    private val active: () -> Boolean,
    private val lost: () -> Unit,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private var watch: Job? = null
    private var lastReport = 0L
    private var reported: Boolean? = null
    private var legacy = false

    fun report(running: Boolean?, legacy: Boolean = false) {
        // A disconnected store cannot extend its own deadline. A healthy
        // unchanged task, on the other hand, sends a pulse every ten seconds.
        val now = clock()
        if (running != null || reported != null || watch == null) lastReport = now
        if (this.legacy == legacy && reported == running && watch?.isActive == true) return
        watch?.cancel()
        reported = running
        this.legacy = legacy
        showActivity(running == true)
        if (legacy && (runningSessions == null || running != true)) return
        watch = scope.launch {
            var checkAt = now + CHECK_MS
            while (true) {
                delay(5_000L)
                val time = clock()
                if (!active()) {
                    // A login page, host chooser or uncommitted navigation
                    // has its own lifetime and timeout.
                    lastReport = time
                    continue
                }
                if (!legacy && time - lastReport >= if (running == null) OFFLINE_MS else STALE_MS) {
                    showActivity(false)
                    lost()
                    return@launch
                }
                if (running != true || runningSessions == null || time < checkAt) continue
                checkAt = time + CHECK_MS
                // Reconcile a missed end event, including with a pre-v2 plugin.
                // Never infer completion from elapsed time or a failed fetch.
                val current = try {
                    runningSessions.invoke()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                if (!active()) continue
                if (current != null) {
                    showActivity(current)
                    if (!current && legacy) return@launch
                } else if (legacy && time - lastReport >= STALE_MS) {
                    showActivity(false)
                    lost()
                    return@launch
                }
            }
        }
    }

    fun reset() {
        watch?.cancel()
        watch = null
        reported = null
        lastReport = 0L
        showActivity(false)
    }

    private companion object {
        // Leave room for DSH's 15 s readiness timeout and up to 10 s of
        // backoff. Repeated unavailable reports share this one deadline.
        const val OFFLINE_MS = 30_000L
        const val STALE_MS = 35_000L
        const val CHECK_MS = 25_000L
    }
}
