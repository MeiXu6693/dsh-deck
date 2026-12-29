package com.meixu6693.dshdeck.webshell

import android.content.Context
import android.media.AudioManager
import android.view.ViewTreeObserver
import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.assistant.AssistantWindow
import com.meixu6693.dshdeck.cap.phone.a11y.ScreenAccessibility
import com.meixu6693.dshdeck.settings.FeatureFlags
import com.meixu6693.dshdeck.ui.theme.animationsOff
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

/** One foreground window owns preparation, capture and transcription. Never restored. */
internal class WakeVoice {
    var closed by mutableStateOf(false)
    var listening by mutableStateOf(false)
    var transcribing by mutableStateOf(false)
    var level by mutableFloatStateOf(0f)
    var seconds by mutableIntStateOf(0)
    var focused = false

    fun canListen(context: Context): Boolean {
        val flags = FeatureFlags.get(context)
        return focused && !closed && flags.vendorWake() && !flags.quitRequested() &&
            ScreenAccessibility.instance.value != null && AssistantWindow.primaryUnlocked(context) &&
            context.getSystemService(AudioManager::class.java)?.mode == AudioManager.MODE_NORMAL
    }
}

@Composable
internal fun WakeVoicePanel(wake: WakeVoice) {
    val cancel = { PreviewVoice.cancelWake(wake) }
    Dialog(onDismissRequest = cancel, properties = DialogProperties(
        usePlatformDefaultWidth = false, securePolicy = SecureFlagPolicy.SecureOn,
    )) {
        val view = LocalView.current
        val context = LocalContext.current
        val still = animationsOff(context)
        val reveal = remember(wake) { Animatable(if (still) 1f else 0f) }
        LaunchedEffect(reveal) {
            if (!still) reveal.animateTo(1f, tween(240))
        }
        DisposableEffect(view, wake) {
            val listener = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
                if (wake.focused && !focused) cancel()
                wake.focused = focused
            }
            view.viewTreeObserver.addOnWindowFocusChangeListener(listener)
            wake.focused = view.hasWindowFocus()
            onDispose {
                view.viewTreeObserver.removeOnWindowFocusChangeListener(listener)
                cancel()
            }
        }
        LaunchedEffect(wake) {
            // Draw the cancel control before opening the microphone. Never start
            // a delayed capture after an interrupted or failed cold start.
            withFrameNanos { }
            val ready = withTimeoutOrNull(8_000) {
                while (!wake.focused || WebShellHostKeeper.current()?.localControl == null) {
                    if (wake.closed || WebShellHostKeeper.state.value is HostState.Failed) return@withTimeoutOrNull false
                    delay(60)
                }
                true
            }
            if (ready == true && wake.canListen(context)) {
                PreviewVoice.startWake(context, wake)
            } else {
                if (!wake.closed && ready != true) Toast.makeText(context, R.string.overlay_voice_host, Toast.LENGTH_LONG).show()
                cancel()
            }
        }
        Box(Modifier.fillMaxSize().navigationBarsPadding().padding(16.dp), contentAlignment = Alignment.BottomCenter) {
            Column(
                Modifier.widthIn(max = 480.dp).fillMaxWidth()
                    .graphicsLayer {
                        alpha = .45f + reveal.value * .55f
                        translationY = (1f - reveal.value) * 48.dp.toPx()
                        scaleX = .92f + reveal.value * .08f
                    }
                    .clip(RoundedCornerShape(32.dp))
                    .background(Brush.verticalGradient(listOf(Color(0xFF202540), Color(0xFF101329))))
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(8.dp).background(if (wake.listening) Color(0xFF67F3CD) else Color(0xFFAFA9FF), CircleShape))
                    Text("Deck", color = Color.White, fontSize = 16.sp)
                    if (wake.listening) Text("${wake.seconds / 60}:" + (wake.seconds % 60).toString().padStart(2, '0'),
                        fontSize = 14.sp, color = Color(0xFFBCD2FA))
                }
                VoiceRibbons(wake, still)
                Text(stringResource(when {
                    wake.listening -> R.string.vendor_wake_listening
                    wake.transcribing -> R.string.voice_converting
                    else -> R.string.overlay_voice_preparing
                }), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = Color.White, fontSize = 18.sp)
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TextButton(onClick = cancel, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.voice_review_cancel), color = Color.White)
                    }
                    if (wake.listening) Button(
                        onClick = { PreviewVoice.finishWake(wake) }, modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFC3F9F3), contentColor = Color(0xFF142238)),
                    ) { Text(stringResource(R.string.vendor_wake_finish)) }
                }
            }
        }
    }
}

@Composable
private fun VoiceRibbons(wake: WakeVoice, still: Boolean) {
    val phase = if (still) null else rememberInfiniteTransition(label = "voice").animateFloat(
        initialValue = 0f, targetValue = (2 * PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(2400, easing = LinearEasing)), label = "flow",
    )
    val energy by animateFloatAsState(if (wake.listening && !still) sqrt(wake.level) else 0f,
        animationSpec = tween(105), label = "level")
    val colors = remember { listOf(Color(0xFF41DFF2), Color(0xFF72FFE1), Color(0xFF89A6FF), Color(0xFFDD8CFF)) }
    Canvas(Modifier.fillMaxWidth().height(96.dp)) {
        val time = phase?.value ?: 0f
        val amplitude = size.height * (if (wake.listening) .10f + .36f * energy else .065f)
        val brush = Brush.horizontalGradient(colors)
        val path = Path()
        repeat(5) { band ->
            path.reset()
            for (i in 0..120) {
                val x = i / 120f
                val envelope = sin(PI * x)
                val wave = sin(x * 4 * PI + time + band * .75) * .70 +
                    sin(x * 7 * PI - time * 2 + band * .48) * .30
                val y = size.height * .5f + amplitude * (envelope * wave).toFloat()
                if (i == 0) path.moveTo(0f, y) else path.lineTo(x * size.width, y)
            }
            drawPath(path, brush, alpha = .075f, style = Stroke(10.dp.toPx()))
            drawPath(path, brush, alpha = .48f + band * .12f, style = Stroke(1.5.dp.toPx()))
        }
    }
}
