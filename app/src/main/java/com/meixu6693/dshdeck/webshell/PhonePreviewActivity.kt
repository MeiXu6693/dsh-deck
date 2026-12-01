package com.meixu6693.dshdeck.webshell

import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.chat.ui.AgentPip
import com.meixu6693.dshdeck.chat.ui.PipMode
import com.meixu6693.dshdeck.chat.ui.PipUi
import com.meixu6693.dshdeck.ui.components.DeckFloatingMark
import com.meixu6693.dshdeck.ui.theme.DeckTheme

/** 手机操作接管：直接复用 Deck 原生 AgentPip 的展开态。 */
class PhonePreviewActivity : ComponentActivity() {

    companion object {
        private const val EXTRA_FULLSCREEN = "fullscreen"
        @Volatile private var live: PhonePreviewActivity? = null

        fun show(context: Context, fullscreen: Boolean = false) {
            live?.let { current ->
                if (fullscreen && !current.fullscreen) current.becomeFullscreen()
                return
            }
            val intent = Intent(context, PhonePreviewActivity::class.java)
                .putExtra(EXTRA_FULLSCREEN, fullscreen)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            runCatching { context.startActivity(intent) }
        }

        fun hide() {
            live?.let { runCatching { it.finish() } }
            live = null
        }
    }

    private var fullscreen = false

    private fun becomeFullscreen() {
        fullscreen = true
        intent.putExtra(EXTRA_FULLSCREEN, true)
        PhonePreviewOverlay.suppressed = true
        PhonePreviewOverlay.hide()
        recreate()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.BLACK))
        fullscreen = intent.getBooleanExtra(EXTRA_FULLSCREEN, false)
        android.util.Log.i("DeckPhonePreview", "activity create fullscreen=$fullscreen")
        live = this
        if (fullscreen) {
            PhonePreviewOverlay.suppressed = true
            PhonePreviewOverlay.hide()
        }
        setContent {
            DeckTheme(dark = true, reduceMotion = true) {
                val app = application as DeckApp
                val frame by app.taskState.previewFrames.collectAsState()
                val input by app.taskState.previewPipInput.collectAsState()
                val needs by app.taskState.previewNeedsYou.collectAsState()
                val done by app.taskState.previewDone.collectAsState()
                val mode = when {
                    needs -> PipMode.NeedsYou
                    done -> PipMode.Done
                    else -> PipMode.Running
                }
                Box(Modifier.fillMaxSize()) {
                    AgentPip(
                        pip = PipUi(visible = true, mode = mode, expanded = true),
                        frame = frame,
                        webContent = false,
                        pipInput = input,
                        soundOn = false,
                        operateEnabled = true,
                        reduceMotion = true,
                        topInset = 0f,
                        bottomInset = 0f,
                        onExpand = {},
                        onCollapse = { finish() },
                        onAttention = {},
                        onClose = { finish() },
                    )
                    if (!fullscreen && frame != null) {
                        DeckFloatingMark(22.dp, Modifier.align(Alignment.TopStart).padding(8.dp))
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!fullscreen) enterPip()
    }

    private fun enterPip() {
        if (Build.VERSION.SDK_INT < 26) return
        val frame = (application as DeckApp).taskState.previewFrames.value
        val width = frame?.width ?: 9
        val height = frame?.height ?: 16
        val ratio = Rational(width.coerceAtLeast(1), height.coerceAtLeast(1))
        runCatching {
            enterPictureInPictureMode(
                PictureInPictureParams.Builder()
                    .setAspectRatio(ratio)
                    .setAutoEnterEnabled(true)
                    .build(),
            )
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (!isInPictureInPictureMode && !fullscreen) finish()
    }

    override fun onDestroy() {
        android.util.Log.i("DeckPhonePreview", "activity destroy fullscreen=$fullscreen")
        if (fullscreen) PhonePreviewOverlay.suppressed = false
        if (live === this) live = null
        super.onDestroy()
    }
}
