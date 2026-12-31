package com.meixu6693.dshdeck.webshell

import android.Manifest
import android.app.Activity
import android.app.KeyguardManager
import android.os.PowerManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.view.Gravity
import android.view.ViewTreeObserver
import android.widget.Toast
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.cap.phone.a11y.OverlayPlacement
import com.meixu6693.dshdeck.cap.phone.a11y.OverlayWindow
import com.meixu6693.dshdeck.remote.RemoteActivity
import com.meixu6693.dshdeck.setup.ui.ChannelSetup
import com.meixu6693.dshdeck.ui.components.ButtonKind
import com.meixu6693.dshdeck.ui.components.ButtonSize
import com.meixu6693.dshdeck.ui.components.DeckButton
import com.meixu6693.dshdeck.ui.components.DeckFloatingMark
import com.meixu6693.dshdeck.ui.theme.DeckShapes
import com.meixu6693.dshdeck.ui.theme.DeckType
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.assistant.AssistantWindow
import com.meixu6693.dshdeck.cap.phone.a11y.ScreenAccessibility
import com.meixu6693.dshdeck.settings.FeatureFlags
import com.meixu6693.dshdeck.ui.theme.animationsOff
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.sqrt

/** One visible capture, either in the usual overlay or a dedicated secure lock-screen window. */
internal class WakeVoice private constructor(val automatic: Boolean, private val lockWindow: Activity? = null) {
    val fromLockScreen get() = lockWindow != null
    var waitingForUnlock by mutableStateOf(false)
        private set

    fun waitForUnlock() {
        val activity = lockWindow ?: return
        waitingForUnlock = true
        // Yield the screen to Android without asking it to dismiss the keyguard.
        activity.setTurnScreenOn(false)
        activity.setShowWhenLocked(false)
        Toast.makeText(activity, R.string.locked_wake_ready, Toast.LENGTH_LONG).show()
    }

    fun unlocked() {
        waitingForUnlock = false
    }

    private var window: OverlayWindow? = null
    var closed = false
        private set
    var transcript by mutableStateOf<String?>(null)
    var sending by mutableStateOf(false)
    var listening by mutableStateOf(false)
    var transcribing by mutableStateOf(false)
    var level by mutableFloatStateOf(0f)
    var seconds by mutableIntStateOf(0)
    var focused = false

    fun close() {
        if (closed) return
        closed = true
        if (showing === this) showing = null
        window?.close()
        window = null
        lockWindow?.finish()
    }

    fun canListen(context: Context) = focused && !closed &&
        (lockWindow?.let { !it.isFinishing && !it.isDestroyed } ?: (window?.isOpen == true)) &&
        context.getSystemService(PowerManager::class.java).isInteractive && permitted(context, fromLockScreen)

    companion object {
        private var showing: WakeVoice? = null

        fun permitted(context: Context, locked: Boolean = false): Boolean {
            val app = context.applicationContext as DeckApp
            val flags = FeatureFlags.get(app)
            val screenAllowed = if (locked) {
                flags.lockedWake()
            } else AssistantWindow.primaryUnlocked(app)
            return screenAllowed && flags.vendorWake() && !flags.quitRequested() && !RemoteActivity.preferred(app) &&
                !app.appAccess.sensitiveUi && !app.phone.smsLogin.privateLoginActive &&
                ScreenAccessibility.instance.value != null &&
                app.getSystemService(AudioManager::class.java)?.mode == AudioManager.MODE_NORMAL &&
                app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        }

        fun available(context: Context, locked: Boolean = false) =
            showing == null && !PreviewVoice.busy && permitted(context, locked) && ChannelSetup(context).completed

        fun locked(activity: Activity): WakeVoice? {
            if (!activity.getSystemService(KeyguardManager::class.java).isKeyguardLocked ||
                !available(activity, locked = true)) return null
            return WakeVoice(FeatureFlags.get(activity).voiceAutoSubmit(), activity).also { showing = it }
        }

        fun open(context: Context) {
            if (!available(context)) return
            val service = ScreenAccessibility.instance.value ?: return
            val wake = WakeVoice(FeatureFlags.get(context).voiceAutoSubmit())
            val overlays = service.overlays()
            val placement = OverlayPlacement(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, y = overlays.area().insetBottom)
            val panel = overlays.open(placement, secure = true) {
                DeckTheme(reduceMotion = animationsOff(context)) { WakeVoicePanel(wake) }
            } ?: return voiceStage("panel-unavailable")
            voiceStage("panel-open")
            showing = wake
            wake.window = panel
            panel.onBack { PreviewVoice.cancelWake(wake) }
            panel.setFocusable(true)
            if (!panel.isOpen) wake.close()
        }
    }
}

@Composable
internal fun WakeVoicePanel(wake: WakeVoice) {
    val cancel = { PreviewVoice.cancelWake(wake) }
    val view = LocalView.current
    val context = LocalContext.current
    DisposableEffect(view, wake) {
        val listener = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            if (wake.focused && !focused && !wake.waitingForUnlock) cancel()
            wake.focused = focused
            if (focused) PreviewVoice.afterUnlock(wake)
        }
        view.viewTreeObserver.addOnWindowFocusChangeListener(listener)
        wake.focused = view.hasWindowFocus()
        onDispose {
            view.viewTreeObserver.removeOnWindowFocusChangeListener(listener)
            cancel()
        }
    }
    LaunchedEffect(wake) {
        // Wait for the visible cancel control. Only start the local runtime, never its UI.
        withFrameNanos { }
        if (wake.closed) return@LaunchedEffect
        if (!WakeVoice.permitted(context, wake.fromLockScreen)) {
            cancel()
            return@LaunchedEffect
        }
        (context.applicationContext as DeckApp).prepareForWork()
        if (WebShellHostKeeper.current() == null) WebShellHostKeeper.startForEntry(context)
        val ready = withTimeoutOrNull(8_000) {
            while (!wake.focused || !context.getSystemService(PowerManager::class.java).isInteractive ||
                WebShellHostKeeper.current()?.localControl == null) {
                if (wake.closed || WebShellHostKeeper.state.value is HostState.Failed) return@withTimeoutOrNull false
                delay(60)
            }
            true
        }
        if (ready == true && wake.canListen(context)) {
            PreviewVoice.startWake(context, wake)
        } else {
            if (!wake.closed && ready != true) {
                voiceStage(if (!wake.focused) "panel-no-focus" else "host-not-ready")
                Toast.makeText(context, R.string.overlay_voice_host, Toast.LENGTH_LONG).show()
            }
            cancel()
        }
    }
    val colors = DeckTheme.colors
    val transcript = wake.transcript
    val title = when {
        wake.waitingForUnlock -> R.string.locked_wake_ready
        wake.sending -> R.string.voice_review_sending
        transcript != null -> R.string.vendor_wake_confirm
        wake.listening -> R.string.vendor_wake_listening
        wake.transcribing -> R.string.voice_converting
        else -> R.string.overlay_voice_preparing
    }
    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.BottomCenter) {
        Surface(
            modifier = Modifier.widthIn(max = 400.dp).fillMaxWidth(),
            shape = DeckShapes.Card, color = colors.surface,
            border = BorderStroke(.5.dp, colors.edge), shadowElevation = 8.dp,
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    DeckFloatingMark(32.dp)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(stringResource(title), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            style = DeckType.BodyStrong, color = colors.ink)
                        if (!wake.sending) Text(
                            stringResource(when {
                                wake.fromLockScreen && transcript == null -> R.string.locked_wake_hint
                                wake.automatic -> R.string.vendor_auto_hint
                                else -> R.string.vendor_review_hint
                            }),
                            style = DeckType.Caption, color = colors.ink2,
                        )
                    }
                    if (wake.listening) {
                        VoiceLevel(wake)
                        Text("${wake.seconds / 60}:" + (wake.seconds % 60).toString().padStart(2, '0'),
                            style = DeckType.Label, color = colors.ink2)
                    }
                }
                if (transcript != null && !wake.sending) {
                    Text(transcript, Modifier.fillMaxWidth().heightIn(max = 160.dp)
                        .verticalScroll(rememberScrollState()), style = DeckType.Body, color = colors.ink)
                }
                if (!wake.sending) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    DeckButton(stringResource(R.string.voice_review_cancel), cancel, Modifier.weight(1f),
                        kind = ButtonKind.Tonal, size = ButtonSize.Medium)
                    if (wake.listening || transcript != null) {
                        DeckButton(
                            stringResource(if (transcript != null) R.string.voice_review_send else R.string.vendor_wake_finish),
                            { if (transcript != null) PreviewVoice.confirmWake(wake) else PreviewVoice.finishWake(wake) },
                            Modifier.weight(1f), size = ButtonSize.Medium,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun VoiceLevel(wake: WakeVoice) {
    val color = DeckTheme.colors.accent
    val level by animateFloatAsState(
        sqrt(wake.level.coerceIn(0f, 1f)), tween(if (DeckTheme.reduceMotion) 0 else 100), label = "input",
    )
    Canvas(Modifier.size(22.dp, 18.dp)) {
        repeat(5) { index ->
            val x = (index + .5f) * size.width / 5
            val height = size.height * (.04f + level * (.4f - .12f * kotlin.math.abs(index - 2)))
            drawLine(color, Offset(x, center.y - height), Offset(x, center.y + height), 2.dp.toPx(), StrokeCap.Round)
        }
    }
}
