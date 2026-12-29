package com.meixu6693.dshdeck.calls.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.calls.*
import com.meixu6693.dshdeck.ui.components.*
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import com.meixu6693.dshdeck.ui.theme.DeckShapes
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import java.text.DateFormat
import java.util.Date
import com.meixu6693.dshdeck.memory.ui.Row

@Composable
internal fun CurrentCallCard(
    state: CallRuntimeState,
    feedback: CallActionResult?,
    canAnswer: Boolean,
    canControl: Boolean,
    modifier: Modifier = Modifier,
    onAnswer: () -> Unit,
    onHangup: () -> Unit,
    onTakeover: () -> Unit,
    onCancelAuto: () -> Unit,
    onTranscript: () -> Unit,
    onSendDtmf: (suspend (String, String) -> CallActionResult)? = null,
) {
    var showActiveTask by rememberSaveable(state.callId) { mutableStateOf(false) }
    if (showActiveTask && state.activeTask != null) {
        val task = state.activeTask
        AlertDialog(
            onDismissRequest = { showActiveTask = false },
            title = { Text(stringResource(R.string.calls_record_brief)) },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(task.goal)
                    task.questions.forEach { Text("• $it") }
                    if (task.context.isNotBlank()) Text(task.context)
                    if (task.constraints.isNotBlank()) Text(task.constraints)
                }
            },
            confirmButton = { TextButton(onClick = { showActiveTask = false }) { Text(stringResource(R.string.calls_collapse)) } },
            modifier = Modifier.testTag("call-active-task-dialog"),
        )
    }
    var keypadCallId by remember { mutableStateOf<String?>(null) }
    val canUseKeypad = state.phase == CallPhase.ACTIVE && state.canSendDtmf && state.callId != null && onSendDtmf != null
    LaunchedEffect(state.callId, state.phase, canUseKeypad) {
        if (!canUseKeypad || keypadCallId != state.callId) keypadCallId = null
    }
    if (canUseKeypad && keypadCallId == state.callId) key(keypadCallId) {
        CallDtmfKeypadDialog(checkNotNull(keypadCallId), { keypadCallId = null }, checkNotNull(onSendDtmf), state.dtmfBusy)
    }

    val cancelAuto = state.autoAnswerStage == CallAutoAnswerStage.COUNTDOWN ||
        state.autoAnswerStage == CallAutoAnswerStage.PREPARING
    val ringing = state.phase == CallPhase.RINGING && state.autoAnswerStage != CallAutoAnswerStage.ANSWERING
    val cancelManual = ringing && state.canTakeOver && !cancelAuto
    val showTakeover = state.canTakeOver && !cancelAuto && !ringing
    val phase = when (state.autoAnswerStage) {
        CallAutoAnswerStage.COUNTDOWN -> state.autoAnswerRemainingSeconds?.let {
            stringResource(R.string.calls_auto_countdown, it)
        } ?: stringResource(R.string.calls_answer_pending)
        CallAutoAnswerStage.PREPARING -> stringResource(R.string.calls_auto_preparing)
        CallAutoAnswerStage.ANSWERING -> stringResource(R.string.calls_auto_answering)
        else -> if (state.aiActive) stringResource(R.string.calls_ai_active) else phaseLabel(state.phase)
    }
    DeckCard(modifier.padding(bottom = 6.dp).testTag("call-current")) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                IconTile(DeckIcons.Phone, if (state.aiActive || cancelAuto) TileTone.Accent else TileTone.Neutral)
                Column(Modifier.weight(1f)) {
                    Text(phase, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val party = state.number?.let { "\u2066$it\u2069" }
                        ?: stringResource(R.string.calls_unknown_number).takeIf { state.direction == CallDirection.INCOMING }
                    val direction = state.direction?.let { directionLabel(it) }
                    val subtitle = listOfNotNull(direction, party).joinToString(" · ")
                    if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                        color = DeckTheme.colors.ink3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (state.aiActive || state.liveTranscript.isNotEmpty()) {
                    IconButton(onClick = onTranscript, modifier = Modifier.testTag("call-current-transcript")) {
                        Icon(DeckIcons.Message, contentDescription = stringResource(R.string.calls_live_transcript),
                            tint = DeckTheme.colors.accent)
                    }
                }
            }
            if (state.aiActive) state.voiceStage?.let { CallVoiceStageRow(it, Modifier.padding(start = 46.dp)) }
            state.liveTranscript.lastOrNull { it.text.isNotBlank() }?.let { latest ->
                Row(Modifier.fillMaxWidth().testTag("call-current-latest"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(callTranscriptSpeakerLabel(latest.role)),
                        style = MaterialTheme.typography.bodySmall, color = DeckTheme.colors.ink3,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 80.dp))
                    Text(latest.text, style = MaterialTheme.typography.bodySmall, color = DeckTheme.colors.ink2,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                }
            }
            if (ringing || showTakeover || cancelAuto || state.canHangUp) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (ringing || showTakeover) {
                        val action = when {
                            cancelManual -> Triple(R.string.calls_cancel_ai_answer, onTakeover, "call-cancel-ai-answer")
                            showTakeover -> Triple(R.string.calls_takeover, onTakeover, "call-takeover")
                            else -> Triple(R.string.calls_answer, onAnswer, "call-answer")
                        }
                        Button(onClick = action.second, enabled = if (cancelManual || showTakeover) canControl else canAnswer,
                            modifier = Modifier.weight(1.25f).heightIn(min = 48.dp).testTag(action.third),
                            shape = DeckShapes.Button, contentPadding = PaddingValues(horizontal = 7.dp, vertical = 6.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = DeckTheme.colors.accent, contentColor = DeckTheme.colors.onAccent),
                        ) { Text(stringResource(action.first), textAlign = TextAlign.Center) }
                    }
                    if (cancelAuto) OutlinedButton(onClick = onCancelAuto, enabled = canControl,
                        modifier = Modifier.weight(1.25f).heightIn(min = 48.dp).testTag("call-cancel-auto"),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                    ) { Text(stringResource(R.string.calls_auto_cancel), textAlign = TextAlign.Center) }
                    if (state.canHangUp) TextButton(onClick = onHangup, enabled = canControl,
                        modifier = Modifier.weight(.85f).heightIn(min = 48.dp).testTag("call-hangup"),
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                    ) { Text(stringResource(R.string.calls_hangup), textAlign = TextAlign.Center,
                        color = if (canControl) MaterialTheme.colorScheme.error else DeckTheme.colors.ink3) }
                }
            }
            if (canUseKeypad) TextButton(
                onClick = { keypadCallId = state.callId }, enabled = canControl && !state.dtmfBusy,
                modifier = Modifier.testTag("call-dtmf-open"),
            ) { Text(stringResource(R.string.calls_dtmf_title)) }
            state.activeTask?.let { task ->
                TextButton(onClick = { showActiveTask = true }, modifier = Modifier.testTag("call-active-task")) {
                    Text(stringResource(R.string.calls_record_brief) + ": " + task.goal, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            feedback?.let {
                Text(it.message, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = if (it.ok) DeckTheme.colors.ink3 else MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
internal fun LiveCallTranscript(callId: String?, lines: List<CallTranscriptLine>) {
    var expanded by rememberSaveable(callId) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.calls_live_transcript), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        if (lines.size > 3) TextButton(onClick = { expanded = !expanded }) {
            Text(stringResource(if (expanded) R.string.calls_collapse else R.string.calls_expand))
        }
    }
    if (lines.isEmpty()) {
        Text(stringResource(R.string.calls_live_waiting), style = MaterialTheme.typography.bodySmall, color = DeckTheme.colors.ink3)
    } else Column(Modifier.testTag("call-live-transcript"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        (if (expanded) lines else lines.takeLast(3)).forEach { line ->
            CallTranscriptText(line)
        }
    }
}

@Composable
internal fun CallReceivePage(
    config: CallConfig, state: CallRuntimeState, ready: Boolean, missing: List<CallSetupStep>, controlsEnabled: Boolean,
    canStartStandby: Boolean, standbyNeedsSetup: Boolean,
    onSetup: () -> Unit, onToggle: (Boolean) -> Unit, onRules: () -> Unit, onBypass: () -> Unit,
    onProfile: (() -> Unit)?,
    onResume: () -> Unit, onInstructions: () -> Unit, onStartStandby: () -> Unit,
) {
    // 都准备好了就不再占一张卡;缺什么才在顶上提示
    if (missing.isNotEmpty()) CallReadyCard(missing, config, standby = false, onOpen = onSetup)
    if (state.aiActive || state.liveTranscript.isNotEmpty()) {
        GroupCard {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                LiveCallTranscript(state.callId, state.liveTranscript)
            }
        }
    }
    val autoLabel = stringResource(R.string.calls_auto_answer)
    val canTurnOn = ready && config.audioVerified && state.phase == CallPhase.IDLE &&
        config.hasIncomingSelection
    val paused = state.autoAnswerStage == CallAutoAnswerStage.PAUSED
    GroupCard {
        ListRow(
            DeckIcons.Bell, autoLabel, autoAnswerSummary(config, state), first = true,
            tone = when (state.autoAnswerStage) {
                CallAutoAnswerStage.STANDBY -> TileTone.Ok
                CallAutoAnswerStage.PAUSED, CallAutoAnswerStage.BLOCKED -> TileTone.Warn
                else -> TileTone.Neutral
            },
        ) {
            DeckSwitch(
                config.autoAnswer, onToggle,
                modifier = Modifier.testTag("call-auto-answer").semantics { contentDescription = autoLabel },
                enabled = controlsEnabled && (config.autoAnswer || canTurnOn),
            )
        }
        if (paused) ListRow(null, stringResource(R.string.calls_auto_resume), titleColor = DeckTheme.colors.accent,
            onClick = onResume.takeIf { controlsEnabled }, modifier = Modifier.testTag("call-resume-auto"))
        // 后台待命正常时不用看;停了、需要处理时才出来
        val standbyStopped = !state.backgroundStandbyRunning && !state.backgroundStandbyStarting
        if (config.autoAnswer && standbyStopped && (canStartStandby || standbyNeedsSetup)) {
            CallBackgroundStandbyRow(config, state, canStartStandby, onStartStandby, onSetup.takeIf { standbyNeedsSetup })
        }
    }

    GroupLabel(stringResource(R.string.calls_rules))
    GroupCard(Modifier.testTag("call-incoming-rules")) {
        ListRow(DeckIcons.Person, stringResource(R.string.calls_rule_scope), first = true, onClick = onRules,
            modifier = Modifier.testTag("call-rules-scope")) { RowValue(rulesSummary(config)); RowChevron() }
        ListRow(DeckIcons.Clock, stringResource(R.string.calls_rule_delay), onClick = onRules,
            modifier = Modifier.testTag("call-rules-delay")) {
            RowValue(stringResource(R.string.calls_seconds_value, config.autoAnswerDelaySeconds)); RowChevron()
        }
        ListRow(DeckIcons.Heart, stringResource(R.string.calls_bypass_title), onClick = onBypass,
            modifier = Modifier.testTag("call-rules-important")) {
            RowValue(if (config.bypassIncomingNumbers.isEmpty()) stringResource(R.string.calls_none_added)
                else stringResource(R.string.calls_numbers_count, config.bypassIncomingNumbers.size))
            RowChevron()
        }
    }

    GroupLabel(stringResource(R.string.calls_how_to_talk))
    GroupCard {
        ListRow(DeckIcons.Message, stringResource(R.string.calls_greeting), first = true,
            onClick = onProfile, modifier = Modifier.testTag("call-settings-profile")) {
            RowValue(stringResource(if (config.greeting.isBlank()) R.string.calls_not_set else R.string.calls_is_set)); RowChevron()
        }
        ListRow(DeckIcons.Doc, stringResource(R.string.calls_instructions_entry), onClick = onInstructions,
            modifier = Modifier.testTag("call-instructions")) { RowChevron() }
    }
    FooterNote(stringResource(R.string.calls_privacy_note))
}

@Composable
private fun autoAnswerSummary(config: CallConfig, state: CallRuntimeState): String = when (state.autoAnswerStage) {
    CallAutoAnswerStage.OFF -> stringResource(when {
        !config.enabled -> R.string.calls_system_default
        !state.manualReady -> R.string.calls_needs_setup
        else -> R.string.calls_auto_off_short
    })
    CallAutoAnswerStage.BLOCKED -> state.autoAnswerBlockedReason ?: stringResource(R.string.calls_needs_setup)
    CallAutoAnswerStage.STANDBY -> stringResource(R.string.calls_auto_standby_short)
    CallAutoAnswerStage.BUSY -> stringResource(R.string.calls_auto_busy)
    CallAutoAnswerStage.PAUSED -> {
        val until = config.autoAnswerPausedUntilMs
        if (until == null) stringResource(R.string.calls_auto_paused)
        else {
            val locale = LocalContext.current.resources.configuration.locales[0]
            val formatter = remember(locale) { DateFormat.getTimeInstance(DateFormat.SHORT, locale) }
            stringResource(R.string.calls_auto_paused_until, formatter.format(Date(until)))
        }
    }
    CallAutoAnswerStage.COUNTDOWN, CallAutoAnswerStage.PREPARING, CallAutoAnswerStage.ANSWERING ->
        stringResource(R.string.calls_answer_pending)
}

@Composable
private fun rulesSummary(config: CallConfig): String = when {
    config.incomingScope == IncomingScope.STRANGERS -> stringResource(R.string.calls_scope_strangers_short)
    config.incomingScope == IncomingScope.ALL -> stringResource(R.string.calls_scope_all_short)
    config.incomingScope == IncomingScope.TYPES -> {
        val resources = LocalContext.current.resources
        config.allowedCallTypes.sortedBy { it.ordinal }.joinToString(", ") { resources.getString(it.title) }
            .ifEmpty { resources.getString(R.string.calls_pick_types) }
    }
    config.allowedIncomingNumbers.isEmpty() -> stringResource(R.string.calls_allowlist_empty_short)
    else -> stringResource(R.string.calls_list_count_short, config.allowedIncomingNumbers.size)
}

@Composable
internal fun CallExpandIcon(expanded: Boolean) {
    Icon(
        DeckIcons.Chevron, null, Modifier.size(16.dp).rotate(if (expanded) -90f else 90f), tint = DeckTheme.colors.ink3,
    )
}

@Composable
internal fun directionLabel(direction: CallDirection): String = stringResource(
    if (direction == CallDirection.INCOMING) R.string.calls_direction_in else R.string.calls_direction_out,
)

@Composable
private fun phaseLabel(phase: CallPhase): String = stringResource(when (phase) {
    CallPhase.DIALING -> R.string.calls_dialing
    CallPhase.RINGING -> R.string.calls_ringing
    CallPhase.CONNECTING -> R.string.calls_connecting
    CallPhase.ACTIVE -> R.string.calls_connected
    CallPhase.HOLDING -> R.string.calls_holding
    CallPhase.DISCONNECTING -> R.string.calls_disconnecting
    CallPhase.UNKNOWN -> R.string.calls_system_active
    CallPhase.IDLE -> R.string.calls_no_current
})
