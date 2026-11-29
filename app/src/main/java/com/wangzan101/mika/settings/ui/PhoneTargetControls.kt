package com.wangzan101.mika.settings.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.BuildConfig
import com.wangzan101.mika.R
import com.wangzan101.mika.core.device.shell.ShellTransport
import com.wangzan101.mika.settings.PhoneTarget
import com.wangzan101.mika.ui.components.FooterNote
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.SegmentedControl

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
