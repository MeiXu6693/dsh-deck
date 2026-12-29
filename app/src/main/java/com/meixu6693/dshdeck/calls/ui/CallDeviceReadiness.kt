package com.meixu6693.dshdeck.calls.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.calls.CallConfig
import com.meixu6693.dshdeck.calls.CallNotifications
import com.meixu6693.dshdeck.calls.CallRuntimeState
import com.meixu6693.dshdeck.calls.CallStandbyService
import com.meixu6693.dshdeck.ui.components.ListRow
import com.meixu6693.dshdeck.ui.components.RowChevron
import com.meixu6693.dshdeck.ui.components.TileTone
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import com.meixu6693.dshdeck.ui.theme.DeckTheme

internal enum class CallNotificationBlock { Permission, App, CallChannel, StandbyChannel, Unknown, None }
internal enum class CallBatteryPolicy { Restricted, Managed, Unrestricted, Unknown }

internal fun notificationSettingsChannel(block: CallNotificationBlock): String? = when (block) {
    CallNotificationBlock.CallChannel -> CallNotifications.CHANNEL
    CallNotificationBlock.StandbyChannel -> CallStandbyService.CHANNEL
    else -> null
}

internal data class CallDeviceReadiness(
    val missingPhonePermissions: List<String>,
    val notificationBlock: CallNotificationBlock,
    val batteryPolicy: CallBatteryPolicy,
) {
    val phoneAllowed: Boolean get() = missingPhonePermissions.isEmpty()
    val callNotificationsAllowed: Boolean get() = notificationBlock == CallNotificationBlock.None ||
        notificationBlock == CallNotificationBlock.StandbyChannel
    val standbyNotificationsAllowed: Boolean get() = notificationBlock == CallNotificationBlock.None
}

internal fun backgroundStandbyStatus(config: CallConfig, state: CallRuntimeState): Int = when {
    !config.autoAnswer -> R.string.calls_background_auto_off
    state.backgroundStandbyStarting -> R.string.calls_background_starting
    state.backgroundStandbyRunning -> R.string.calls_background_running
    else -> R.string.calls_background_not_running
}

@Composable
internal fun CallBackgroundStandbyRow(
    config: CallConfig, state: CallRuntimeState, canStart: Boolean,
    onStart: () -> Unit, onBlocked: (() -> Unit)? = null,
) {
    val stopped = !state.backgroundStandbyStarting && !state.backgroundStandbyRunning
    val canAct = stopped && config.autoAnswer
    val action = if (canAct && canStart) onStart else onBlocked.takeIf { canAct }
    ListRow(
        DeckIcons.Shield, stringResource(R.string.calls_background_service),
        stringResource(backgroundStandbyStatus(config, state)),
        tone = if (state.backgroundStandbyRunning) TileTone.Ok else TileTone.Neutral,
        detail = action?.let { stringResource(if (canStart) R.string.calls_background_start else R.string.calls_device_and_permissions) },
        detailColor = DeckTheme.colors.accent, onClick = action,
    ) { if (action != null) RowChevron() }
}
