package com.meixu6693.dshdeck.webshell

import android.Manifest
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Base64
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import com.meixu6693.dshdeck.assistant.AssistantWindow
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.harness.HarnessHostControl
import com.meixu6693.dshdeck.remote.RemoteActivity
import com.meixu6693.dshdeck.settings.FeatureFlags
import com.meixu6693.dshdeck.voice.PcmRecorder
import com.meixu6693.dshdeck.voice.Wav
import java.lang.ref.WeakReference
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Development diagnostics only. Never include window titles, ids or speech data. */
internal fun voiceStage(stage: String) {
    if (BuildConfig.DEBUG || BuildConfig.APPLICATION_ID.endsWith(".dev")) android.util.Log.i("DeckVoice", stage)
}

/** One request per capture. Only a pre-authorized wake can bypass review. */
internal object PreviewVoice {
    private const val MAX_MS = 60_000
    private const val REVIEW_MS = 85_000L
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // Optional foreground permission prompt only. A capture belongs to the local host.
    fun interface MicrophonePrompt { fun request() }
    private var prompt = WeakReference<MicrophonePrompt>(null)

    private class Capture(
        val app: Context,
        val control: HarnessHostControl,
        val x: Float?,
        val y: Float?,
        val wake: WakeVoice?,
    ) {
        val overlay = VoiceReviewOverlay(app)
        private val started = android.os.SystemClock.elapsedRealtime()
        fun stage(name: String) {
            voiceStage("$name ms=${android.os.SystemClock.elapsedRealtime() - started}")
        }
        val token = UUID.randomUUID().toString()
        val gate = PreviewVoiceGate()
        val mic = PcmRecorder(maxMs = MAX_MS)
        var cancelOnDrop = false
        var live = false
        val screenEvents = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (current !== this@Capture || gate.sending) return
                if (intent.action == Intent.ACTION_USER_PRESENT) wake?.let { afterUnlock(it) }
                else if (wake?.waitingForUnlock != true) cancel()
            }
        }
        var pendingText: String? = null
        var unlockDeadline = 0L
        fun unlocked() = AssistantWindow.primaryUnlocked(app) &&
            !app.getSystemService(KeyguardManager::class.java).isDeviceLocked
        var job: Job? = null
        var silenceWatch: Job? = null
        fun valid() = WebShellHostKeeper.current()?.localControl === control &&
            (wake == null || wake.canListen(app)) &&
            !RemoteActivity.preferred(app) && app.getSystemService(PowerManager::class.java)?.isInteractive == true &&
            (wake?.fromLockScreen == true && !gate.sending || unlocked())
    }

    private var current: Capture? = null
    val busy get() = current != null
    var fromCapsule by mutableStateOf(false)
        private set
    // Includes the short readiness handshake, so releasing early always disarms it.
    var recording by mutableStateOf(false)
        private set
    var label by mutableStateOf<String?>(null)
        private set

    fun attach(host: MicrophonePrompt) {
        prompt = WeakReference(host)
    }

    fun detach(host: MicrophonePrompt) {
        if (prompt.get() === host) prompt.clear()
    }

    private fun hint(app: Context, id: Int) = Toast.makeText(app, id, Toast.LENGTH_LONG).show()

    fun startWake(context: Context, wake: WakeVoice) {
        if (current == null && !wake.closed) start(context, wake = wake)
        if (current?.wake !== wake) wake.close()
    }

    fun cancelWake(wake: WakeVoice) {
        if (wake.closed) return
        if (current?.wake === wake && !wake.sending) clear(null)
        else wake.close()
    }

    fun confirmWake(wake: WakeVoice) {
        val capture = current ?: return
        if (capture.wake !== wake || wake.transcript == null || wake.sending) return
        if (capture.valid()) confirm(capture, 0) else clear(R.string.overlay_voice_closed)
    }

    fun finishWake(wake: WakeVoice) {
        if (current?.wake === wake && wake.listening) finish()
    }

    fun start(context: Context, x: Float? = null, y: Float? = null, wake: WakeVoice? = null) {
        if (current != null) return
        val app = context.applicationContext
        if (RemoteActivity.preferred(app)) return hint(app, R.string.overlay_voice_local)
        val control = WebShellHostKeeper.current()?.localControl ?: return hint(app, R.string.overlay_voice_host)
        val capture = Capture(app, control, x, y, wake)
        if (!capture.valid()) return
        ContextCompat.registerReceiver(app, capture.screenEvents, IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
            if (wake?.fromLockScreen == true) addAction(Intent.ACTION_USER_PRESENT)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        WakeReplies.stopPreview()
        current = capture
        fromCapsule = wake == null
        recording = true
        label = app.getString(R.string.overlay_voice_preparing)
        capture.stage("prepare")
        main.postDelayed(prepareTimeout, 5_000)
        capture.request { control.voice(if (wake == null) "begin" else "wake", token) }
    }

    private fun Capture.request(block: suspend Capture.() -> JsonObject) {
        if (!valid()) return clear(R.string.overlay_voice_closed)
        job = scope.launch {
            val result = runCatching { block() }.getOrNull()
            if (current !== this@request) return@launch
            if (result == null) {
                clear(if (gate.sending) R.string.voice_review_unknown else R.string.overlay_voice_error)
            } else if (!gate.sending && !valid()) {
                clear(R.string.overlay_voice_closed)
            } else {
                reply(this@request, result)
            }
        }
    }

    private suspend fun ready(capture: Capture) {
        val wake = capture.wake
        if (!capture.gate.ready(reply = wake != null)) return
        capture.stage("ready")
        main.removeCallbacks(prepareTimeout)
        val host = capture.app
        if (host.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            clear(null)
            if (capture.wake == null) prompt.get()?.request() ?: hint(host, R.string.overlay_voice_foreground)
            else hint(host, R.string.overlay_voice_foreground)
            return
        }
        if (wake != null) {
            WakeReplies.play(host, current = { current === capture && capture.valid() }) {
                wake.replying = true
                capture.stage("reply")
            }
            wake.replying = false
            if (current !== capture || !capture.gate.replyFinished()) return
            if (!capture.valid()) return clear(null)
        }
        if (!runCatching { capture.mic.start(scope) }.getOrDefault(false)) {
            clear(R.string.overlay_voice_mic)
            return
        }
        capture.live = true
        if (wake != null) {
            wake.listening = true
            capture.silenceWatch = scope.launch { watchSpeech(capture, wake) }
        }
        capture.stage("recording")
        updateLabel(capture)
        main.postDelayed(limit, MAX_MS.toLong())
    }

    // Only hands-free capture uses a silence endpoint. A press always owns its release.
    private suspend fun watchSpeech(capture: Capture, wake: WakeVoice) {
        val started = android.os.SystemClock.elapsedRealtime()
        var lastSpeech = 0L
        var voiced = 0
        var nextCheck = 0L
        while (current === capture && recording) {
            delay(50)
            if (current !== capture || !recording) return
            val elapsed = android.os.SystemClock.elapsedRealtime() - started
            if (elapsed >= nextCheck) {
                if (!wake.canListen(capture.app)) return clear(null)
                nextCheck = elapsed + 200
            }
            if (elapsed > 1500 && capture.mic.silenced) return clear(R.string.overlay_voice_mic)
            val level = capture.mic.level
            wake.level = level
            wake.seconds = (elapsed / 1000).toInt()
            if (level >= 0.035f) {
                lastSpeech = elapsed
                voiced++
            } else if (voiced < 3) {
                // Ignore isolated transients such as the launch chime or a tap.
                voiced = 0
            }
            if (voiced >= 3 && elapsed - lastSpeech >= 1400) return finish()
            if (voiced < 3 && elapsed >= 8000) return clear(R.string.overlay_voice_empty)
        }
    }

    private val prepareTimeout = Runnable {
        val capture = current ?: return@Runnable
        capture.stage("prepare-timeout")
        clear(R.string.overlay_voice_unreachable)
    }
    private val limit = Runnable { finish() }
    private val expired = Runnable {
        clear(if (current?.gate?.sending == true) R.string.voice_review_unknown else R.string.overlay_voice_timeout)
    }

    fun move(x: Float, y: Float) {
        val capture = current ?: return
        if (!recording || capture.x == null || capture.y == null) return
        val outside = PreviewVoiceGate.outside(x - capture.x, y - capture.y, capture.app.resources.displayMetrics.density)
        if (capture.cancelOnDrop == outside) return
        capture.cancelOnDrop = outside
        updateLabel(capture)
    }

    private fun updateLabel(capture: Capture) {
        label = capture.app.getString(when {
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
        capture.silenceWatch?.cancel()
        capture.wake?.let { it.listening = false; it.transcribing = true }
        label = capture.app.getString(R.string.voice_converting)
        main.removeCallbacks(limit)
        main.postDelayed(expired, 90_000)
        capture.request {
            val encoded = withContext(Dispatchers.IO) {
                runCatching {
                    val pcm = capture.mic.stop()
                    if (pcm.isEmpty() || capture.mic.silenced) null
                    else Base64.encodeToString(Wav.encode(pcm), Base64.NO_WRAP)
                }.getOrNull()
            }
            if (encoded == null) return@request JsonObject(mapOf("status" to JsonPrimitive("mic")))
            for ((index, chunk) in encoded.chunked(48 * 1024).withIndex()) {
                check(valid())
                val response = control.voice("audio", token, index, chunk)
                if (response["status"] != JsonPrimitive("received")) return@request response
            }
            check(valid())
            control.voice("transcribe", token)
        }
    }

    private fun review(capture: Capture, reply: JsonObject) {
        if (!capture.gate.acceptsResult) return
        val text = (reply["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val rows = reply["targets"] as? JsonArray
        if (text.isNullOrBlank() || text.length > 8192 || rows == null || !capture.gate.review(rows.size)) {
            clear(R.string.overlay_voice_error)
            return
        }
        val targets = rows.map { row ->
            if (row == JsonNull && rows.size == 1) null
            else (row as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() && it.length <= 96 } ?: run {
                clear(R.string.overlay_voice_error)
                return
            }
        }
        main.removeCallbacks(expired)
        main.postDelayed(expired, REVIEW_MS)
        label = null
        capture.stage("preview")
        capture.wake?.let { wake ->
            if (targets.size != 1 || targets.single() != null || !capture.valid()) {
                clear(R.string.overlay_voice_closed)
                return
            }
            wake.transcribing = false
            if (wake.fromLockScreen) {
                capture.pendingText = text
                capture.unlockDeadline = SystemClock.elapsedRealtime() + REVIEW_MS
                wake.waitForUnlock()
                afterUnlock(wake)
            } else deliver(capture, wake, text)
            return
        }
        val opened = runCatching {
            capture.overlay.open(
                text, targets, dismiss = { if (current === capture && !capture.gate.sending) clear(null) },
                send = { index -> confirm(capture, index) },
            )
        }.getOrDefault(false)
        if (!opened) clear(R.string.voice_review_unavailable)
    }

    // Keyguard visibility, window focus and USER_PRESENT can arrive in any order.
    // Only a focused, unlocked window may consume the result, and only once.
    fun afterUnlock(wake: WakeVoice) {
        val capture = current ?: return
        if (capture.wake !== wake || !wake.waitingForUnlock || !wake.focused || !capture.unlocked()) return
        val text = capture.pendingText ?: return
        if (SystemClock.elapsedRealtime() >= capture.unlockDeadline || !capture.valid()) return clear(null)
        capture.pendingText = null
        wake.unlocked()
        deliver(capture, wake, text)
    }

    private fun deliver(capture: Capture, wake: WakeVoice, text: String) {
        if (wake.automatic && FeatureFlags.get(capture.app).voiceAutoSubmit()) confirm(capture, 0)
        else wake.transcript = text
    }

    private fun confirm(capture: Capture, index: Int) {
        if (current !== capture) return
        if (!capture.unlocked() || !capture.valid()) return clear(null)
        if (!capture.gate.confirm(index)) return
        capture.overlay.close()
        capture.wake?.sending = true
        label = capture.app.getString(R.string.voice_review_sending)
        main.removeCallbacks(expired)
        main.postDelayed(expired, 30_000)
        capture.request { control.voice("confirm", token, index) }
    }

    private suspend fun reply(capture: Capture, reply: JsonObject) {
        val status = (reply["status"] as? JsonPrimitive)?.content
        if (status == "ready") { ready(capture); return }
        if (status == "review") { review(capture, reply); return }
        val message = when (status) {
            "sent" -> when {
                !capture.gate.sending -> return
                capture.wake != null -> R.string.vendor_wake_sent
                else -> R.string.voice_review_sent
            }
            "send-failed" -> R.string.voice_review_unknown
            "timeout" -> if (capture.gate.sending) R.string.voice_review_unknown else R.string.overlay_voice_timeout
            "disabled" -> R.string.overlay_voice_install
            "unprepared" -> R.string.overlay_voice_prepare
            "signin" -> R.string.overlay_voice_signin
            "workspace" -> R.string.vendor_wake_workspace_missing
            "closed", "changed" -> R.string.overlay_voice_closed
            "mic" -> R.string.overlay_voice_mic
            "empty" -> R.string.overlay_voice_empty
            "invalid" -> R.string.overlay_voice_limit
            else -> if (capture.gate.sending) R.string.voice_review_unknown else R.string.overlay_voice_error
        }
        clear(message, notifyHost = status == "mic")
    }

    fun cancel() = clear(null)

    fun cancelRecording() { if (recording) clear(null) }

    private fun clear(message: Int?, notifyHost: Boolean = true) {
        val capture = current ?: return
        current = null
        capture.wake?.close()
        capture.silenceWatch?.cancel()
        capture.app.unregisterReceiver(capture.screenEvents)
        capture.gate.cancel()
        fromCapsule = false
        recording = false
        label = null
        main.removeCallbacks(prepareTimeout)
        main.removeCallbacks(limit)
        main.removeCallbacks(expired)
        capture.overlay.close()
        capture.mic.cancel()
        capture.job?.cancel()
        if (notifyHost) scope.launch { runCatching { capture.control.voice("cancel", capture.token) } }
        capture.stage(if (message == null) "closed" else "closed " + capture.app.resources.getResourceEntryName(message))
        if (message != null) hint(capture.app, message)
    }
}
