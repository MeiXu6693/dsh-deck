package com.meixu6693.dshdeck.assistant

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import androidx.core.content.ContextCompat
import com.meixu6693.dshdeck.DeckQuit
import com.meixu6693.dshdeck.remote.RemoteActivity
import com.meixu6693.dshdeck.setup.ui.ChannelSetup
import com.meixu6693.dshdeck.ui.MainActivity
import com.meixu6693.dshdeck.webshell.WebShellActivity
import com.meixu6693.dshdeck.webshell.WakeVoice
import com.meixu6693.dshdeck.settings.FeatureFlags

class DeckAssistant : VoiceInteractionService() {
    private val disabled = VoiceInteractionSession.SHOW_WITH_ASSIST or VoiceInteractionSession.SHOW_WITH_SCREENSHOT
    private var listening = false
    private val requests = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val id = intent.getStringExtra(AssistantWindow.REQUEST) ?: return
            if (!listening || !AssistantWindow.active(context)) return
            // Only this one foreground read requests context. Android still
            // enforces the user's assist settings and the activity's policy.
            try {
                setDisabledShowContext(VoiceInteractionSession.SHOW_WITH_SCREENSHOT)
                showSession(Bundle().apply { putString(AssistantWindow.REQUEST, id) },
                    VoiceInteractionSession.SHOW_WITH_ASSIST)
            } catch (_: RuntimeException) {
                // A role change can tear down the binding in flight.
            } finally {
                runCatching { setDisabledShowContext(disabled) }
            }
        }
    }

    override fun onReady() {
        super.onReady()
        setDisabledShowContext(disabled)
        sendBroadcast(Intent(this, com.meixu6693.dshdeck.webshell.AssistantReadyReceiver::class.java))
        if (!listening) {
            ContextCompat.registerReceiver(this, requests, IntentFilter(AssistantWindow.REQUEST),
                ContextCompat.RECEIVER_NOT_EXPORTED)
            listening = true
        }
    }

    override fun onLaunchVoiceAssistFromKeyguard() {
        LockedAssistantActivity.launch(this)
    }

    private fun stopListening() {
        if (listening) unregisterReceiver(requests)
        listening = false
    }

    override fun onShutdown() {
        stopListening()
        super.onShutdown()
    }

    override fun onDestroy() {
        stopListening()
        super.onDestroy()
    }
}

class DeckAssistantSessions : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession =
        object : VoiceInteractionSession(this@DeckAssistantSessions) {
            private var reading: String? = null
            private val timer = Handler(Looper.getMainLooper())
            private val expire = Runnable { if (reading != null) finishRead(null) }

            private fun finishRead(state: AssistState?) {
                val id = reading ?: return
                reading = null
                timer.removeCallbacks(expire)
                AssistantWindow.complete(id, state)
                hide()
            }

            override fun onHandleAssist(state: AssistState) {
                if (reading != null && state.isFocused) finishRead(state)
            }

            override fun onHide() {
                timer.removeCallbacks(expire)
                reading?.let { AssistantWindow.complete(it, null) }
                reading = null
                super.onHide()
            }

            override fun onCreate() {
                super.onCreate()
                setUiEnabled(false)
            }

            override fun onShow(args: Bundle?, showFlags: Int) {
                super.onShow(args, showFlags)
                reading?.let { AssistantWindow.complete(it, null) }
                timer.removeCallbacks(expire)
                reading = args?.getString(AssistantWindow.REQUEST)
                AssistantWindow.contextAllowed = userDisabledShowContext and SHOW_WITH_ASSIST == 0
                reading?.let { id ->
                    if (!AssistantWindow.accepts(id) || !AssistantWindow.contextAllowed) finishRead(null)
                    else timer.postDelayed(expire, AssistantWindow.TIMEOUT_MS)
                    return
                }
                val app = applicationContext
                if (FeatureFlags.get(app).vendorWake()) {
                    hide()
                    // Only explicit system gestures may arm hands-free recording.
                    if (showFlags and (SHOW_SOURCE_ASSIST_GESTURE or SHOW_SOURCE_PUSH_TO_TALK) != 0) {
                        if (app.getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
                            LockedAssistantActivity.launch(app)
                        } else timer.postDelayed({ WakeVoice.open(app) }, 200)
                    }
                    return
                }
                val target = when {
                    RemoteActivity.preferred(app) -> Intent(app, RemoteActivity::class.java)
                    ChannelSetup(app).completed -> WebShellActivity.intent(app)
                    else -> Intent(app, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
                }
                try {
                    DeckQuit.resume(app)
                    app.startActivity(target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                } finally {
                    hide()
                }
            }
        }
}
