package com.meixu6693.dshdeck.webshell

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.view.Gravity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.cap.phone.a11y.OverlayPlacement
import com.meixu6693.dshdeck.cap.phone.a11y.OverlayWindow
import com.meixu6693.dshdeck.cap.phone.a11y.ScreenAccessibility
import com.meixu6693.dshdeck.ui.components.ButtonKind
import com.meixu6693.dshdeck.ui.components.DeckButton
import com.meixu6693.dshdeck.ui.theme.DeckShapes
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckType
import com.meixu6693.dshdeck.ui.theme.animationsOff

/** Only visible for one transcript. Consume outside taps instead of forwarding them to the app below. */
internal class VoiceReviewOverlay(private val context: Context) {
    private var window: OverlayWindow? = null
    private var receiver: BroadcastReceiver? = null

    private fun unlocked() = context.getSystemService(PowerManager::class.java)?.isInteractive == true &&
        context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false

    fun open(text: String, targets: List<String?>, dismiss: () -> Unit, send: (Int) -> Unit): Boolean {
        val service = ScreenAccessibility.instance.value ?: return false
        if (!unlocked() || window != null) return false
        val card = service.overlays().open(OverlayPlacement(Gravity.CENTER), secure = true) {
            DeckTheme(reduceMotion = animationsOff(context)) {
                ReviewCard(text, targets, dismiss) { if (unlocked()) send(it) else dismiss() }
            }
        } ?: return false
        window = card
        card.setFullScreen(true)
        card.setFocusable(true)
        card.onBack(dismiss)
        val off = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = dismiss()
        }
        ContextCompat.registerReceiver(context, off, IntentFilter(Intent.ACTION_SCREEN_OFF), ContextCompat.RECEIVER_NOT_EXPORTED)
        receiver = off
        return card.isOpen && unlocked()
    }

    fun close() {
        receiver?.let { context.unregisterReceiver(it) }
        receiver = null
        window?.close()
        window = null
    }
}

@Composable
private fun ReviewCard(text: String, targets: List<String?>, dismiss: () -> Unit, send: (Int) -> Unit) {
    val c = DeckTheme.colors
    var choice by remember { mutableIntStateOf(if (targets.size == 1) 0 else -1) }
    val cancel = stringResource(R.string.voice_review_cancel)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(Modifier.matchParentSize().background(c.floatShadow.copy(alpha = 0.28f))
            .clickable(onClickLabel = cancel, onClick = dismiss))
        Surface(
            modifier = Modifier.safeDrawingPadding().padding(20.dp).widthIn(max = 400.dp).fillMaxWidth(),
            shape = DeckShapes.Card, color = c.surface, shadowElevation = 8.dp,
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.voice_review_title), style = DeckType.Title, color = c.ink)
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(text, style = DeckType.Body, color = c.ink)
                    if (targets.size == 1) {
                        val destination = targets.single()?.let { stringResource(R.string.voice_review_target, it) }
                            ?: stringResource(R.string.voice_review_new)
                        Text(destination, style = DeckType.Label, color = c.accent)
                    } else {
                        Text(stringResource(R.string.voice_review_select), style = DeckType.Label, color = c.ink)
                        targets.forEachIndexed { index, target ->
                            DeckButton("${index + 1}  $target", { choice = index }, Modifier.fillMaxWidth(),
                                kind = if (index == choice) ButtonKind.Primary else ButtonKind.Tonal)
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    DeckButton(cancel, dismiss, Modifier.weight(1f), kind = ButtonKind.Tonal)
                    DeckButton(stringResource(R.string.voice_review_send), { send(choice) }, Modifier.weight(1f),
                        enabled = choice in targets.indices)
                }
            }
        }
    }
}
