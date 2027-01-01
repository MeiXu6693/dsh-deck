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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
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
import com.meixu6693.dshdeck.ui.components.DeckLogo
import com.meixu6693.dshdeck.ui.components.DialogActions
import com.meixu6693.dshdeck.ui.components.DialogButton
import com.meixu6693.dshdeck.ui.theme.DeckIcons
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
    var replying by mutableStateOf(false)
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
        wake.replying -> R.string.vendor_wake_replying
        wake.listening -> R.string.vendor_wake_listening
        wake.transcribing -> R.string.voice_converting
        else -> R.string.overlay_voice_preparing
    }
    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.BottomCenter) {
        Surface(
            modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth(),
            shape = DeckShapes.Composer, color = colors.surface, contentColor = colors.ink,
            border = BorderStroke(0.5.dp, colors.hair), shadowElevation = 6.dp,
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                // Keep the controls visible even with large text or a long transcription in landscape.
                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        DeckLogo(32.dp)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            if (wake.listening || transcript != null || wake.sending) {
                                Text(stringResource(title), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                    style = DeckType.DialogTitle)
                            } else {
                                Text("DSH", style = DeckType.DialogTitle)
                            }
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
                            Text("${wake.seconds / 60}:" + (wake.seconds % 60).toString().padStart(2, '0'),
                                style = DeckType.Label.copy(fontFeatureSettings = "tnum"), color = colors.ink2)
                        }
                    }
                    if (transcript != null && !wake.sending) {
                        Text(transcript, Modifier.fillMaxWidth().heightIn(max = 160.dp)
                            .verticalScroll(rememberScrollState()), style = DeckType.Body)
                    }
                }
                if (!wake.sending && transcript == null) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        VoiceAction(DeckIcons.Close, R.string.voice_review_cancel, cancel)
                        if (wake.listening) {
                            VoiceLevel(wake, Modifier.weight(1f).height(24.dp).padding(horizontal = 4.dp))
                            VoiceAction(DeckIcons.Stop, R.string.vendor_wake_finish) { PreviewVoice.finishWake(wake) }
                        } else {
                            Text(stringResource(title), Modifier.padding(start = 4.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite }, style = DeckType.Caption, color = colors.ink2)
                        }
                    }
                } else if (!wake.sending) {
                    DialogActions(Modifier.padding(horizontal = 8.dp)) {
                        DialogButton(stringResource(R.string.voice_review_cancel), cancel, kind = ButtonKind.Secondary)
                        DialogButton(stringResource(R.string.voice_review_send), { PreviewVoice.confirmWake(wake) })
                    }
                }
            }
        }
    }
}

@Composable
private fun VoiceAction(icon: ImageVector, label: Int, onClick: () -> Unit) {
    val c = DeckTheme.colors
    IconButton(onClick, Modifier.size(48.dp)) {
        Box(Modifier.size(32.dp).background(c.selector, DeckShapes.Pill), contentAlignment = Alignment.Center) {
            Icon(icon, stringResource(label), Modifier.size(22.dp), tint = c.ink)
        }
    }
}

@Composable
private fun VoiceLevel(wake: WakeVoice, modifier: Modifier) {
    val color = DeckTheme.colors.ink2
    val reduceMotion = DeckTheme.reduceMotion
    // DSH samples the last four seconds at 50 ms. Only amplitudes are held while listening.
    val levels = remember(wake) { FloatArray(80) }
    var next by remember(wake) { mutableIntStateOf(0) }
    LaunchedEffect(wake, reduceMotion) {
        if (reduceMotion) return@LaunchedEffect
        while (true) {
            levels[next] = wake.level
            next = (next + 1) % levels.size
            delay(50)
        }
    }
    Canvas(modifier) {
        if (reduceMotion) {
            drawLine(color.copy(alpha = .25f), Offset(0f, center.y), Offset(size.width, center.y), 2.dp.toPx())
            drawLine(color, Offset(0f, center.y), Offset(size.width * sqrt(wake.level.coerceIn(0f, 1f)), center.y), 2.dp.toPx())
        } else {
            val step = size.width / levels.size
            repeat(levels.size) { index ->
                val level = levels[(next + index) % levels.size]
                val x = (index + .5f) * step
                val height = size.height * (.025f + .425f * (level * 5f).coerceIn(0f, 1f))
                drawLine(color.copy(alpha = .25f + index / 120f), Offset(x, center.y - height),
                    Offset(x, center.y + height), step * .375f, StrokeCap.Round)
            }
        }
    }
}
