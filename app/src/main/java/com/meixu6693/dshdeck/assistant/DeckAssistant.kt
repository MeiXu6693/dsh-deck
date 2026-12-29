package com.meixu6693.dshdeck.assistant

import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import com.meixu6693.dshdeck.DeckQuit
import com.meixu6693.dshdeck.remote.RemoteActivity
import com.meixu6693.dshdeck.setup.ui.ChannelSetup
import com.meixu6693.dshdeck.ui.MainActivity
import com.meixu6693.dshdeck.webshell.WebShellActivity

class DeckAssistant : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        com.meixu6693.dshdeck.webshell.DeckRecovery.request(this)
        setDisabledShowContext(VoiceInteractionSession.SHOW_WITH_ASSIST or VoiceInteractionSession.SHOW_WITH_SCREENSHOT)
    }
}

class DeckAssistantSessions : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession =
        object : VoiceInteractionSession(this@DeckAssistantSessions) {
            override fun onCreate() {
                super.onCreate()
                setUiEnabled(false)
            }

            override fun onShow(args: Bundle?, showFlags: Int) {
                super.onShow(args, showFlags)
                // Only a user invocation may open a window or clear an explicit quit.
                val app = applicationContext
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
