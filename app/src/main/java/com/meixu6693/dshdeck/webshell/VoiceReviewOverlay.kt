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
import com.meixu6693.dshdeck.ui.components.DeckDialogPanel
import com.meixu6693.dshdeck.ui.components.DialogButton
import com.meixu6693.dshdeck.ui.components.RadioRow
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
        Box(Modifier.matchParentSize().background(c.mask).clickable(onClickLabel = cancel, onClick = dismiss))
        DeckDialogPanel(
            modifier = Modifier.safeDrawingPadding().padding(24.dp),
            title = { Text(stringResource(R.string.voice_review_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(text)
                    if (targets.size == 1) {
                        val destination = targets.single()?.let { stringResource(R.string.voice_review_target, it) }
                            ?: stringResource(R.string.voice_review_new)
                        Text(destination, style = DeckType.Caption, color = c.ink2)
                    } else {
                        Text(stringResource(R.string.voice_review_select), style = DeckType.Label)
                        Column {
                            targets.forEachIndexed { index, target ->
                                RadioRow("${index + 1}  $target", selected = index == choice,
                                    onClick = { choice = index }, first = index == 0)
                            }
                        }
                    }
                }
            },
        ) {
            DialogButton(cancel, dismiss, kind = ButtonKind.Secondary)
            DialogButton(stringResource(R.string.voice_review_send), { send(choice) }, enabled = choice in targets.indices)
        }
    }
}
