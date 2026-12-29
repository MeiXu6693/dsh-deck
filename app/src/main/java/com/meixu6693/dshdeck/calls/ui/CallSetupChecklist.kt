package com.meixu6693.dshdeck.calls.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.calls.CallConfig
import com.meixu6693.dshdeck.calls.CallVoiceStage
import com.meixu6693.dshdeck.ui.components.ButtonKind
import com.meixu6693.dshdeck.ui.components.ButtonSize
import com.meixu6693.dshdeck.ui.components.IconTile
import com.meixu6693.dshdeck.ui.components.DeckButton
import com.meixu6693.dshdeck.ui.components.DeckCard
import com.meixu6693.dshdeck.ui.components.TileTone
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import com.meixu6693.dshdeck.ui.theme.DeckShapes
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckType

/** What an AI phone call needs on this phone, in the order a person sets it up. */
internal enum class CallSetupStep { Voice, Phone, Helper, Audio, Standby }

private fun CallSetupStep.title(): Int = when (this) {
    CallSetupStep.Voice -> R.string.calls_step_voice
    CallSetupStep.Phone -> R.string.calls_step_phone
    CallSetupStep.Helper -> R.string.calls_helper_name
    CallSetupStep.Audio -> R.string.calls_step_audio
    CallSetupStep.Standby -> R.string.calls_step_standby
}

/** Top of the receive and call tabs: ready, or how many steps are left, one tap from the checklist. */
@Composable
internal fun CallReadyCard(missing: List<CallSetupStep>, config: CallConfig, standby: Boolean, onOpen: () -> Unit) {
    val c = DeckTheme.colors
    val done = missing.isEmpty()
    DeckCard(Modifier.padding(bottom = 10.dp).testTag("call-ready-card")) {
        Row(
            Modifier.fillMaxWidth().background(if (done) c.surface else c.warnSoft).padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            if (done) IconTile(DeckIcons.Check, TileTone.Ok)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    if (done) stringResource(R.string.calls_ready_title) else stringResource(R.string.calls_ready_missing, missing.size),
                    style = DeckType.Title, color = if (done) c.ink else c.warn,
                )
                Text(
                    when {
                        !done -> missing.map { step ->
                            stringResource(if (step == CallSetupStep.Voice) R.string.calls_step_voice_missing else step.title())
                        }.joinToString(" · ")
                        standby -> stringResource(R.string.calls_ready_standby, config.autoAnswerDelaySeconds)
                        else -> stringResource(R.string.calls_ready_manual)
                    },
                    style = DeckType.Caption, color = c.ink2,
                )
            }
            DeckButton(
                stringResource(if (done) R.string.calls_ready_view else R.string.calls_ready_finish), onOpen,
                Modifier.testTag("call-ready-open"), kind = if (done) ButtonKind.Tonal else ButtonKind.Primary, size = ButtonSize.Small,
            )
        }
    }
}

/** ⑫: three cells, the lit one is what Deck is doing now, so a pause never looks like a hang. */
@Composable
internal fun CallVoiceStageRow(stage: CallVoiceStage, modifier: Modifier = Modifier) {
    val c = DeckTheme.colors
    val now = stringResource(R.string.calls_stage_now, stringResource(stage.label()))
    Row(modifier.testTag("call-voice-stage").semantics(mergeDescendants = true) { contentDescription = now },
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        CallVoiceStage.entries.forEach { s ->
            val lit = s == stage
            Text(
                stringResource(s.label()),
                Modifier.background(if (lit) c.okSoft else c.fill, DeckShapes.Pill).padding(horizontal = 10.dp, vertical = 3.dp)
                    .then(if (lit) Modifier.testTag("call-voice-stage-now") else Modifier),
                style = DeckType.Caption, color = if (lit) c.ok else c.ink3,
            )
        }
    }
}

private fun CallVoiceStage.label(): Int = when (this) {
    CallVoiceStage.Listening -> R.string.calls_stage_listen
    CallVoiceStage.Thinking -> R.string.calls_stage_think
    CallVoiceStage.Speaking -> R.string.calls_stage_speak
}
