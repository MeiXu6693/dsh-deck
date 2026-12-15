package com.meixu6693.dshdeck.harness

import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.cap.phone.PhoneServices
import com.meixu6693.dshdeck.cap.phone.a11y.ScreenAccessibility
import com.meixu6693.dshdeck.core.cap.phone.grant.PhoneCapabilityGroup
import com.meixu6693.dshdeck.core.device.shell.BuiltinShellStatus
import com.meixu6693.dshdeck.settings.Prerequisites
import com.meixu6693.dshdeck.settings.SystemStatus
import com.meixu6693.dshdeck.ui.components.DeckDialog
import com.meixu6693.dshdeck.ui.components.DeckSwitch
import com.meixu6693.dshdeck.ui.components.GroupCard
import com.meixu6693.dshdeck.ui.components.ListRow
import com.meixu6693.dshdeck.ui.components.PageScaffold
import com.meixu6693.dshdeck.ui.components.RowChevron
import com.meixu6693.dshdeck.ui.components.RowValue
import com.meixu6693.dshdeck.ui.openInBrowser
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@Composable
internal fun HarnessPhoneControlScreen(
    status: SystemStatus,
    onAccessibility: () -> Unit,
    onPair: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val phone = remember(context) { PhoneServices.of(context) }
    val settings = remember(context) { PhoneControlSettings.get(context) }
    val enabled by settings.enabled.collectAsState()
    val helper by phone.hub.shell.collectAsState()
    val accessibility by ScreenAccessibility.instance.collectAsState()
    val shizuku by phone.shellManager.shizuku.state.collectAsState()
    val scope = rememberCoroutineScope()
    var responsive by remember(helper) { mutableStateOf(false) }
    var connecting by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf(false) }
    var revoke by remember { mutableStateOf<Int?>(null) }
    val usable = enabled && responsive && accessibility != null
    val supported = status.sdkInt >= Prerequisites.MIN_SDK

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { phone.shellManager.refreshShizukuAsync() }
    LaunchedEffect(enabled, helper) {
        responsive = enabled && helper != null && phone.shellManager.isResponsive(helper)
    }

    val openShizuku = {
        if (!phone.shellManager.shizuku.openGrantPermissionOrApp(context)) {
            openInBrowser(context, "https://shizuku.rikka.app/guide/setup/")
        }
        Unit
    }

    fun enable() {
        if (connecting) return
        scope.launch {
            connecting = true
            try {
                settings.setEnabled(true)
                val ready = withTimeoutOrNull(55_000L) { phone.shellManager.readyHelper() } != null
                responsive = ready
                when {
                    accessibility == null -> onAccessibility()
                    ready -> phone.setupPrompt.clear()
                    shizuku.running && !shizuku.permissionGranted -> openShizuku()
                    phone.shellControl.paired || !shizuku.installed -> onPair()
                    else -> openShizuku()
                }
            } finally {
                connecting = false
            }
        }
    }

    PageScaffold(stringResource(R.string.settings_phone_ops), onBack, scrollState = rememberScrollState()) {
        GroupCard {
            ListRow(DeckIcons.Phone, stringResource(R.string.phone_control_plugin), first = true) {
                DeckSwitch(enabled, settings::setEnabled)
            }
            ListRow(DeckIcons.Link, stringResource(when {
                !enabled -> R.string.phone_control_disabled
                usable -> R.string.phone_control_available
                connecting -> R.string.phone_control_connecting
                else -> R.string.phone_control_setup_required
            }))
            if (!usable && !connecting && supported) {
                ListRow(DeckIcons.Link, stringResource(R.string.phone_control_enable), onClick = ::enable) { RowChevron() }
            }
            ListRow(DeckIcons.Gear, stringResource(R.string.phone_connection_details), onClick = { details = !details }) {
                RowValue(stringResource(if (details) R.string.phone_details_hide else R.string.phone_details_show))
            }
        }
        if (enabled && supported) {
            GroupCard {
                var refresh by remember { mutableStateOf(0) }
                val grants = settings.grants
                ListRow(DeckIcons.Shield, stringResource(R.string.phone_grants_group), first = true)
                PhoneCapabilityGroup.entries.forEach { group ->
                    val on = remember(refresh) { grants.isGroupEnabled(group) }
                    ListRow(DeckIcons.Shield, stringResource(grantGroupLabel(group)), onClick = {
                        grants.setGroupEnabled(group, !on)
                        settings.saveGrants()
                        refresh++
                    }) { RowValue(stringResource(if (on) R.string.phone_grant_on else R.string.phone_grant_off)) }
                }
                val apps = remember(refresh) { grants.grantedApps().keys.toList() }
                if (apps.isEmpty()) {
                    ListRow(DeckIcons.Shield, stringResource(R.string.phone_granted_apps_none))
                } else {
                    apps.forEach { target ->
                        ListRow(DeckIcons.Close, target.packageName, onClick = {
                            grants.revoke(target)
                            settings.saveGrants()
                            refresh++
                        }) { RowValue(stringResource(R.string.phone_grant_revoke)) }
                    }
                }
            }
        }
        if (details && supported) {
            GroupCard {
                val source = phone.hub.currentSource()
                val shizukuValue = when {
                    responsive && source == com.meixu6693.dshdeck.core.device.shell.HelperSource.Shizuku -> R.string.phone_connection_live
                    !shizuku.installed -> R.string.phone_shizuku_not_installed
                    !shizuku.running -> R.string.phone_shizuku_not_running
                    !shizuku.permissionGranted -> R.string.phone_shizuku_perm_needed
                    else -> R.string.phone_shizuku_ready
                }
                ListRow(DeckIcons.Shield, stringResource(R.string.phone_shizuku_group), first = true) {
                    RowValue(stringResource(shizukuValue))
                }
                ListRow(DeckIcons.Shield, stringResource(R.string.phone_open_shizuku_permissions), onClick = openShizuku) { RowChevron() }
                val wirelessValue = when {
                    responsive && source == com.meixu6693.dshdeck.core.device.shell.HelperSource.WirelessDebugging -> R.string.phone_connection_live
                    !phone.shellControl.paired -> R.string.phone_wireless_unpaired
                    status.builtinShell == BuiltinShellStatus.WirelessDebuggingOff -> R.string.phone_wireless_off
                    else -> R.string.phone_wireless_paired
                }
                ListRow(DeckIcons.Link, stringResource(R.string.phone_wireless_status), onClick = onPair) {
                    RowValue(stringResource(wirelessValue))
                }
                if (phone.shellControl.paired) {
                    ListRow(DeckIcons.Close, stringResource(R.string.phone_wireless_revoke),
                        onClick = { revoke = R.string.phone_wireless_forget_question })
                }
                ListRow(DeckIcons.Shield, stringResource(R.string.phone_revoke_grants),
                    onClick = { revoke = R.string.phone_revoke_grants_question })
            }
        }
    }
    revoke?.let { prompt ->
        DeckDialog(
            onDismissRequest = { revoke = null },
            title = { Text(stringResource(prompt)) },
            confirmButton = {
                TextButton(onClick = {
                    revoke = null
                    if (prompt == R.string.phone_wireless_forget_question) scope.launch { phone.shellManager.forgetWireless() }
                    else settings.revoke()
                }) { Text(stringResource(R.string.action_approve)) }
            },
            dismissButton = { TextButton(onClick = { revoke = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

private fun grantGroupLabel(group: PhoneCapabilityGroup): Int = when (group) {
    PhoneCapabilityGroup.OBSERVE -> R.string.phone_grant_group_observe
    PhoneCapabilityGroup.INPUT -> R.string.phone_grant_group_input
    PhoneCapabilityGroup.LAUNCH_APP -> R.string.phone_grant_group_launch
    PhoneCapabilityGroup.SYSTEM_COMMAND -> R.string.phone_grant_group_system
}
