package com.meixu6693.dshdeck.remote

import android.os.SystemClock
import com.meixu6693.dshdeck.webshell.PhonePreviewPopup
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The badge describes the Host. It grants no phone access and never settles a turn. */
internal class RemoteHostState(
    private val scope: CoroutineScope,
    private val owner: Any,
    private val site: OfficialDsh?,
    private val active: () -> Boolean,
    private val lost: () -> Unit,
) {
    private var watch: Job? = null
    private var lastReport = 0L
    private var reported: Boolean? = null
    private var legacy = false

    fun report(running: Boolean?, legacy: Boolean = false) {
        // A disconnected store cannot extend its own deadline. A healthy
        // unchanged task, on the other hand, sends a pulse every ten seconds.
        val now = SystemClock.elapsedRealtime()
        if (running != null || reported != null || watch == null) lastReport = now
        if (this.legacy == legacy && reported == running && watch?.isActive == true) return
        watch?.cancel()
        reported = running
        this.legacy = legacy
        PhonePreviewPopup.showRemoteActivity(owner, running == true)
        if (legacy && (site == null || running != true)) return
        watch = scope.launch {
            var checkAt = now + CHECK_MS
            while (true) {
                delay(5_000L)
                val time = SystemClock.elapsedRealtime()
                if (!active()) {
                    // A login page, host chooser or uncommitted navigation
                    // has its own lifetime and timeout.
                    lastReport = time
                    continue
                }
                if (!legacy && time - lastReport >= if (running == null) OFFLINE_MS else STALE_MS) {
                    PhonePreviewPopup.showRemoteActivity(owner, false)
                    lost()
                    return@launch
                }
                if (running != true || site == null || time < checkAt) continue
                checkAt = time + CHECK_MS
                // Reconcile a missed end event, including with a pre-v2 plugin.
                // Never infer completion from elapsed time or a failed fetch.
                val current = try {
                    site.hasRunningSessions()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                if (!active()) continue
                if (current != null) {
                    PhonePreviewPopup.showRemoteActivity(owner, current)
                    if (!current && legacy) return@launch
                } else if (legacy && time - lastReport >= STALE_MS) {
                    PhonePreviewPopup.showRemoteActivity(owner, false)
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
        PhonePreviewPopup.showRemoteActivity(owner, false)
    }

    private companion object {
        const val OFFLINE_MS = 20_000L
        const val STALE_MS = 35_000L
        const val CHECK_MS = 25_000L
    }
}
