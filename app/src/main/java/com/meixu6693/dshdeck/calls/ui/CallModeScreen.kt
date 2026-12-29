package com.meixu6693.dshdeck.calls.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.voice.model.CallEngine
import com.meixu6693.dshdeck.voice.model.SttSelection
import com.meixu6693.dshdeck.voice.model.SttSelectionController
import com.meixu6693.dshdeck.voice.model.ThinkModel
import com.meixu6693.dshdeck.voice.model.VoiceCatalogSnapshot
import com.meixu6693.dshdeck.voice.model.VoiceSelections
import com.meixu6693.dshdeck.settings.ui.models.use
import com.meixu6693.dshdeck.voice.ui.nameOf

/** True when a call could not hear with this listen choice: device recognition only hears the microphone. */
internal fun VoiceSelections.listenUnusableForCalls(): Boolean = when (val s = stt) {
    is SttSelection.Model -> s.ref == SttSelectionController.SYSTEM_STT_REF
    else -> true
}

/** One line for the hub row and the phone page: which engine calls use. */
@Composable
internal fun callModeLine(snapshot: VoiceCatalogSnapshot, engine: CallEngine): String = when (engine) {
    CallEngine.Standard -> stringResource(R.string.voice_call_mode_standard_line)
    CallEngine.Realtime -> stringResource(
        R.string.voice_call_mode_realtime_line,
        snapshot.nameOf(snapshot.selections.realtime) ?: stringResource(R.string.voice_hub_none),
    )
}

/** 「想」那一行的提示:选了轻模型时说明没配轻模型会用主模型([deskModel] 就是这样退的);选主模型不用提示。 */
internal fun thinkFallbackHint(think: ThinkModel): Int? = when (think) {
    ThinkModel.Light -> R.string.call_mode_think_light_note
    ThinkModel.Main -> null
}

/** 「自动挂断」里选中的是哪一行:现成的分钟数、自定义、或不自动挂。 */
internal sealed interface IdleChoice {
    data class Preset(val minutes: Int) : IdleChoice
    data class Custom(val minutes: Int) : IdleChoice
    data object Never : IdleChoice
}

internal fun idleChoiceOf(minutes: Int): IdleChoice = when {
    minutes <= VoiceSelections.NEVER_IDLE -> IdleChoice.Never
    minutes in VoiceSelections.IDLE_PRESETS -> IdleChoice.Preset(minutes)
    else -> IdleChoice.Custom(minutes)
}

/** 自定义时长框里的字能不能存:1 到 120 分钟的整数。 */
internal fun customIdleMinutes(text: String): Int? =
    text.trim().toIntOrNull()?.takeIf { it in VoiceSelections.MIN_IDLE_MINUTES..VoiceSelections.MAX_IDLE_MINUTES }
