package com.meixu6693.dshdeck.assistant

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Display
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.animationsOff
import com.meixu6693.dshdeck.ui.theme.appearanceDark
import com.meixu6693.dshdeck.webshell.PreviewVoice
import com.meixu6693.dshdeck.webshell.WakeVoice
import com.meixu6693.dshdeck.webshell.WakeVoicePanel
import com.meixu6693.dshdeck.webshell.voiceStage

/** Only this isolated recording window may cover the keyguard. Never restore a recording. */
class LockedAssistantActivity : ComponentActivity() {
    private var capture: WakeVoice? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        @Suppress("DEPRECATION")
        if (savedInstanceState != null || windowManager.defaultDisplay.displayId != Display.DEFAULT_DISPLAY) {
            finish()
            return
        }
        val wake = WakeVoice.locked(this) ?: return finish()
        capture = wake
        setContent {
            BackHandler { PreviewVoice.cancelWake(wake) }
            DeckTheme(dark = appearanceDark(), reduceMotion = animationsOff(this)) {
                Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.BottomCenter) {
                    WakeVoicePanel(wake)
                }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) capture?.let { PreviewVoice.afterUnlock(it) }
    }

    override fun onStop() {
        capture?.let { if (!it.waitingForUnlock) PreviewVoice.cancelWake(it) }
        super.onStop()
    }

    override fun onDestroy() {
        capture?.let { PreviewVoice.cancelWake(it) }
        capture = null
        super.onDestroy()
    }

    companion object {
        internal fun launch(context: Context) {
            runCatching {
                context.startActivity(Intent(context, LockedAssistantActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure { voiceStage("locked-panel-unavailable") }
        }
    }
}
