package com.meixu6693.dshdeck.webshell

import android.Manifest
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.voice.PcmRecorder
import com.meixu6693.dshdeck.voice.Wav
import java.lang.ref.WeakReference
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Only the open DSH composer selects a provider and writes the unsent draft. */
internal object PreviewVoice {
    private const val MAX_MS = 60_000
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var shell = WeakReference<WebShellActivity>(null)

    private class Capture(
        val session: String,
        val host: WebShellActivity,
        val x: Float?,
        val y: Float?,
    ) {
        val token = UUID.randomUUID().toString()
        val gate = PreviewVoiceGate()
        val mic = PcmRecorder(maxMs = MAX_MS)
        var cancelOnDrop = false
        var live = false
        fun send(action: String, chunk: String = "") = host.sendPreviewVoice(JSONObject()
            .put("type", "deck-preview-voice").put("action", action).put("id", token)
            .put("session", session).put("chunk", chunk))
    }

    private var composer: String? = null
    private var current: Capture? = null
    var fromCapsule by mutableStateOf(false)
        private set
    // Includes the short readiness handshake, so releasing early always disarms it.
    var recording by mutableStateOf(false)
        private set
    var label by mutableStateOf<String?>(null)
        private set

    fun attach(host: WebShellActivity) {
        if (shell.get() === host) return
        shell.get()?.let { detach(it) }
        shell = WeakReference(host)
    }

    fun detach(host: WebShellActivity) {
        reset(host)
        if (shell.get() === host) shell.clear()
    }

    fun reset(host: WebShellActivity) {
        if (current?.host === host) clear(null, notifyWeb = false)
        if (shell.get() === host) composer = null
    }

    fun composerChanged(host: WebShellActivity, opened: String?, closed: String?) {
        if (shell.get() !== host) return
        val next = when {
            !opened.isNullOrBlank() -> opened
            closed != null && composer == closed -> null
            else -> return
        }
        if (composer != next) clear(R.string.overlay_voice_closed)
        composer = next
    }

    private fun hint(host: WebShellActivity, id: Int) =
        Toast.makeText(host, id, Toast.LENGTH_LONG).show()

    fun start(
        session: String? = composer,
        capsule: Boolean = false,
        x: Float? = null,
        y: Float? = null,
    ): Boolean {
        val host = shell.get()?.takeUnless { it.isDestroyed || it.isFinishing } ?: return false
        if (current != null) return false
        if (!PreviewVoiceGate.matches(composer, session)) {
            hint(host, if (composer == null) R.string.overlay_voice_open else R.string.overlay_voice_wrong)
            return false
        }
        val capture = Capture(checkNotNull(session), host, x, y)
        current = capture
        fromCapsule = capsule
        recording = true
        label = host.getString(R.string.overlay_voice_preparing)
        // The optional speech plugin must exist before we ask for microphone access.
        main.postDelayed(noComposer, 5_000)
        if (!capture.send("begin")) {
            clear(R.string.overlay_voice_open, notifyWeb = false)
            return false
        }
        return true
    }

    private fun ready(capture: Capture) {
        if (!capture.gate.ready()) return
        main.removeCallbacks(noComposer)
        val host = capture.host
        if (host.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            clear(null)
            host.requestPreviewMicrophone()
            return
        }
        if (!runCatching { capture.mic.start() }.getOrDefault(false)) {
            clear(R.string.overlay_voice_mic)
            return
        }
        capture.live = true
        updateLabel(capture)
        main.postDelayed(limit, MAX_MS.toLong())
    }

    private val noComposer = Runnable { clear(R.string.overlay_voice_open) }
    private val limit = Runnable { finish() }
    private val expired = Runnable { clear(R.string.overlay_voice_timeout) }

    fun move(x: Float, y: Float) {
        val capture = current ?: return
        if (!recording || capture.x == null || capture.y == null) return
        val outside = PreviewVoiceGate.outside(x - capture.x, y - capture.y, capture.host.resources.displayMetrics.density)
        if (capture.cancelOnDrop == outside) return
        capture.cancelOnDrop = outside
        updateLabel(capture)
    }

    private fun updateLabel(capture: Capture) {
        label = capture.host.getString(when {
            capture.cancelOnDrop -> R.string.overlay_voice_cancel
            !capture.live -> R.string.overlay_voice_preparing
            capture.x == null -> R.string.overlay_voice_again
            else -> R.string.overlay_voice_record
        })
    }

    fun finish() {
        val capture = current ?: return
        if (!recording) return
        if (capture.cancelOnDrop) { clear(null); return }
        if (!capture.gate.release()) { clear(R.string.overlay_voice_early); return }
        recording = false
        label = capture.host.getString(R.string.voice_converting)
        main.removeCallbacks(limit)
        main.postDelayed(expired, 90_000)
        scope.launch {
            val encoded = withContext(Dispatchers.IO) {
                runCatching {
                    val pcm = capture.mic.stop()
                    if (pcm.isEmpty() || capture.mic.silenced.value) null
                    else Base64.encodeToString(Wav.encode(pcm), Base64.NO_WRAP)
                }.getOrNull()
            }
            if (current !== capture || !capture.gate.acceptsResult) return@launch
            if (encoded == null) { clear(R.string.overlay_voice_mic); return@launch }
            for (chunk in encoded.chunked(48 * 1024)) {
                if (!capture.send("audio", chunk)) { clear(R.string.overlay_voice_closed); return@launch }
            }
            if (!capture.send("finish")) clear(R.string.overlay_voice_closed)
        }
    }

    fun reply(host: WebShellActivity, raw: String) {
        val capture = current ?: return
        if (capture.host !== host || raw.length > 1024) return
        val reply = runCatching { JSONObject(raw) }.getOrNull() ?: return
        if (capture.token != reply.optString("id")) return
        val status = reply.optString("status")
        if (status == "ready") { ready(capture); return }
        val message = when (status) {
            "disabled" -> R.string.overlay_voice_install
            "unprepared" -> R.string.overlay_voice_prepare
            "signin" -> R.string.overlay_voice_signin
            "closed", "changed" -> R.string.overlay_voice_closed
            "done" -> if (capture.gate.acceptsResult) R.string.overlay_voice_done else return
            "conflict" -> R.string.overlay_voice_conflict
            "empty" -> R.string.overlay_voice_empty
            "invalid" -> R.string.overlay_voice_limit
            "timeout" -> R.string.overlay_voice_timeout
            else -> R.string.overlay_voice_error
        }
        clear(message, notifyWeb = false)
    }

    fun cancelRecording() { if (recording) clear(null) }

    private fun clear(message: Int?, notifyWeb: Boolean = true) {
        val capture = current ?: return
        current = null
        capture.gate.cancel()
        fromCapsule = false
        recording = false
        label = null
        main.removeCallbacks(noComposer)
        main.removeCallbacks(limit)
        main.removeCallbacks(expired)
        capture.mic.cancel()
        if (notifyWeb) capture.send("cancel")
        if (message != null) hint(capture.host, message)
    }
}
