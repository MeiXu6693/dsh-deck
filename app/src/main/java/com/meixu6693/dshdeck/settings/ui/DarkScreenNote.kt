package com.meixu6693.dshdeck.settings.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.cap.phone.setup.DarkScreenAccess
import com.meixu6693.dshdeck.cap.phone.setup.DarkScreenChannel

/** 设置行下面的状态说明:探到哪条授权通道、还是只能黑浮层/不可用。 */
@Composable
internal fun darkScreenNote(access: DarkScreenAccess?): String {
    val summary = stringResource(R.string.settings_dark_screen_sub)
    if (access == null) return summary
    if (!access.available) return summary + "\n" + stringResource(R.string.settings_dark_screen_unavailable)
    if (access.overlayMode) return summary + "\n" + stringResource(R.string.settings_dark_screen_overlay)
    return summary + "\n" + stringResource(R.string.settings_dark_screen_active, channelLabel(access.channel))
}

@Composable
private fun channelLabel(channel: DarkScreenChannel): String = when (channel) {
    DarkScreenChannel.Shizuku -> stringResource(R.string.phone_transport_shizuku)
    DarkScreenChannel.Root -> stringResource(R.string.phone_root_group)
    DarkScreenChannel.Wireless -> stringResource(R.string.phone_transport_wireless)
    DarkScreenChannel.Usb -> "USB"
    DarkScreenChannel.None -> ""
}
