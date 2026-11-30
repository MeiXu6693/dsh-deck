package com.meixu6693.dshdeck.settings.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.core.device.shell.ShellTransport
import com.meixu6693.dshdeck.settings.PhoneTarget
import com.meixu6693.dshdeck.ui.components.FooterNote
import com.meixu6693.dshdeck.ui.components.GroupCard
import com.meixu6693.dshdeck.ui.components.GroupLabel
import com.meixu6693.dshdeck.ui.components.SegmentedControl

@Composable
internal fun PhoneTargetPicker(target: PhoneTarget, select: (PhoneTarget) -> Unit) {
    if (BuildConfig.HARNESS_PRODUCT) return
    GroupLabel(stringResource(R.string.phone_target_title))
    GroupCard {
        SegmentedControl(
            listOf(stringResource(R.string.phone_target_native), stringResource(R.string.phone_target_twoyi), stringResource(R.string.phone_target_other_guest)),
            target.ordinal,
            { select(PhoneTarget.entries[it]) },
            Modifier.padding(12.dp),
            tags = listOf("phone-target-android", "phone-target-twoyi", "phone-target-other"),
        )
    }
}

@Composable
internal fun AndroidTransportPicker(transport: ShellTransport, select: (ShellTransport) -> Unit) {
    GroupLabel(stringResource(R.string.phone_transport_title))
    GroupCard {
        val options = listOf(
            ShellTransport.Auto to stringResource(R.string.phone_transport_auto),
            ShellTransport.WirelessDebugging to stringResource(R.string.phone_transport_wireless),
            ShellTransport.Shizuku to stringResource(R.string.phone_transport_shizuku),
        )
        SegmentedControl(
            options.map { it.second },
            options.indexOfFirst { it.first == transport },
            { select(options[it].first) },
            Modifier.padding(12.dp),
            tags = options.map { "phone-transport-${it.first.name}" },
        )
    }
    FooterNote(stringResource(R.string.phone_transport_sub))
}
