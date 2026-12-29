package com.meixu6693.dshdeck.setup.ui

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.repeatOnLifecycle
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.cap.phone.PhoneServices
import com.meixu6693.dshdeck.core.device.shell.BuiltinShellStatus
import com.meixu6693.dshdeck.core.device.shell.ShizukuPlatformState
import com.meixu6693.dshdeck.i18n.tr
import com.meixu6693.dshdeck.settings.Prerequisites
import com.meixu6693.dshdeck.settings.AccessibilityState
import com.meixu6693.dshdeck.settings.DeckPermission
import com.meixu6693.dshdeck.settings.DeckPermissions
import com.meixu6693.dshdeck.settings.SystemStatus
import com.meixu6693.dshdeck.settings.ui.Fix
import com.meixu6693.dshdeck.settings.ui.PhoneSetupScreen
import com.meixu6693.dshdeck.ui.components.DeckButton
import com.meixu6693.dshdeck.ui.components.DeckDialog
import com.meixu6693.dshdeck.ui.components.DeckLogo
import com.meixu6693.dshdeck.ui.components.FooterNote
import com.meixu6693.dshdeck.ui.components.GroupCard
import com.meixu6693.dshdeck.ui.components.ListRow
import com.meixu6693.dshdeck.ui.components.PageBackground
import com.meixu6693.dshdeck.ui.components.RowChevron
import com.meixu6693.dshdeck.ui.openInBrowser
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckType

internal enum class ShizukuAction { Install, Start, Grant, Connect }

internal fun shizukuAction(state: ShizukuPlatformState) = when {
    !state.installed -> ShizukuAction.Install
    !state.running -> ShizukuAction.Start
    !state.permissionGranted -> ShizukuAction.Grant
    else -> ShizukuAction.Connect
}

@Composable
internal fun FirstRunPhoneSetup(
    status: SystemStatus, version: String?, onFix: (Fix) -> Unit, onEnter: () -> Unit,
    remote: Boolean, request: (DeckPermission) -> Unit,
) {
    if (status.sdkInt < Prerequisites.MIN_SDK) {
        LaunchedEffect(Unit) { onEnter() }
        return
    }
    val context = LocalContext.current
    val phone = PhoneServices.of(context)
    val helper by phone.hub.shell.collectAsState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val enter by rememberUpdatedState(onEnter)
    var wireless by rememberSaveable { mutableStateOf(false) }
    var connecting by rememberSaveable { mutableStateOf(false) }
    var assistant by rememberSaveable { mutableStateOf(DeckPermissions.assistantHeld(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { assistant = DeckPermissions.assistantHeld(context) }
    val onboarding = remember(context) { context.getSharedPreferences("setup_permissions", Context.MODE_PRIVATE) }
    var offerAssistant by rememberSaveable {
        mutableStateOf(!assistant && DeckPermission.Assistant.supported(context) &&
            !onboarding.getBoolean("assistantOffered", false))
    }
    if (offerAssistant) {
        // One invitation across local and remote setup. Opening Settings still requires a tap.
        LaunchedEffect(Unit) { onboarding.edit().putBoolean("assistantOffered", true).apply() }
        DeckDialog(
            onDismissRequest = { offerAssistant = false },
            title = { Text(tr(R.string.setup_assistant_title)) },
            text = { Text(tr(R.string.setup_assistant_help)) },
            dismissButton = {
                TextButton(onClick = { offerAssistant = false }) { Text(tr(R.string.first_run_phone_later)) }
            },
            confirmButton = {
                TextButton(onClick = {
                    offerAssistant = false
                    request(DeckPermission.Assistant)
                }) { Text(tr(R.string.setup_assistant_settings)) }
            },
        )
    }

    // 配对码和 Shizuku 授权都可能在后台完成。回到前台，确认助手真的可用再进入。
    LaunchedEffect(helper, lifecycle, status.builtinShell, wireless, status.wirelessPaired, connecting, offerAssistant) {
        if (offerAssistant || (remote && !connecting)) return@LaunchedEffect
        val shell = helper ?: return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if ((!wireless || phone.shellControl.paired) && phone.shellManager.isResponsive(shell)) enter()
        }
    }
    if (wireless) {
        PhoneSetupScreen(status, repair = false, onFix = onFix, wirelessOnly = true) { wireless = false }
        return
    }
    val root by phone.shellManager.root.state.collectAsState()
    FirstRunPhoneChoices(status, version, onEnter, remote = remote, rootHint = root.startHint,
        assistant = assistant, request = request, onRoot = {
        connecting = true
        if (root.startGrant == com.meixu6693.dshdeck.core.device.shell.RootGrant.Granted) onFix(Fix.RetryPhoneHelper)
        else phone.shellManager.root.requestStart()
    }, onAdb = {
        connecting = true
        phone.shellManager.setSourceEnabled(com.meixu6693.dshdeck.core.device.shell.HelperSource.WirelessDebugging, true)
        wireless = true
        if (phone.shellControl.paired) onFix(Fix.RetryPhoneHelper)
    }, onShizuku = {
        connecting = true
        phone.shellManager.setSourceEnabled(com.meixu6693.dshdeck.core.device.shell.HelperSource.Shizuku, true)
        val service = phone.shellManager.shizuku
        if (service.state.value.ready) onFix(Fix.RetryPhoneHelper)
        else if (!service.openGrantPermissionOrApp(context)) {
            openInBrowser(context, "https://shizuku.rikka.app/guide/setup/")
        }
    })
}

@Composable
internal fun FirstRunPhoneChoices(
    status: SystemStatus, version: String?, onEnter: () -> Unit, onAdb: () -> Unit, onShizuku: () -> Unit,
    rootHint: Int? = null, onRoot: () -> Unit = {}, remote: Boolean = false,
    assistant: Boolean = false, request: (DeckPermission) -> Unit = {},
) {
    var basic by rememberSaveable { mutableStateOf(false) }
    val accessible = status.accessibility == AccessibilityState.On
    val ready = assistant || accessible || status.builtinShell == BuiltinShellStatus.Running
    val shizukuHint = when (shizukuAction(status.shizuku)) {
        ShizukuAction.Install -> R.string.phone_shizuku_action_install_sub
        ShizukuAction.Start -> R.string.phone_shizuku_action_start_sub
        ShizukuAction.Grant -> R.string.phone_shizuku_setup_authorize
        ShizukuAction.Connect -> R.string.first_run_phone_granted
    }
    val colors = DeckTheme.colors
    PageBackground {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                DeckLogo(60.dp, Modifier.padding(top = 32.dp))
                Text(if (remote) tr(R.string.remote_title) else tr(R.string.channel_setup_ready) + version?.let { " · " + tr(R.string.channel_setup_ready_help, it) }.orEmpty(),
                    Modifier.padding(top = 12.dp), style = DeckType.Caption, color = colors.ok, textAlign = TextAlign.Center)
                Text(tr(R.string.first_run_phone_title), Modifier.padding(top = 12.dp),
                    style = DeckType.LargeTitle, color = colors.ink, textAlign = TextAlign.Center)
                Text(tr(if (remote) R.string.remote_phone_intro else R.string.first_run_phone_intro), Modifier.padding(top = 8.dp),
                    style = DeckType.Value, color = colors.ink2, textAlign = TextAlign.Center)
                GroupCard(Modifier.padding(top = 22.dp)) {
                    ListRow(DeckIcons.Link, tr(R.string.phone_wireless_status),
                        subtitle = tr(if (status.wirelessPaired == true) R.string.first_run_phone_paired else R.string.first_run_phone_adb),
                        first = true, onClick = onAdb, modifier = Modifier.testTag("first-run-adb")) { RowChevron() }
                    ListRow(DeckIcons.Shield, tr(R.string.phone_shizuku_group), subtitle = tr(shizukuHint),
                        onClick = onShizuku, modifier = Modifier.testTag("first-run-shizuku")) { RowChevron() }
                    if (rootHint != null) {
                        ListRow(DeckIcons.Shield, tr(R.string.phone_root_group), subtitle = tr(rootHint),
                            onClick = onRoot, modifier = Modifier.testTag("first-run-root")) { RowChevron() }
                    }
                    ListRow(DeckIcons.Phone, tr(R.string.phone_basic_control), subtitle = tr(R.string.phone_basic_intro),
                        onClick = { basic = !basic }, modifier = Modifier.testTag("first-run-basic")) { RowChevron() }
                    if (basic) {
                        ListRow(null, tr(R.string.channel_setup_permission_accessibility),
                            subtitle = tr(R.string.channel_setup_permission_accessibility_help),
                            detail = tr(if (accessible) R.string.channel_setup_permission_granted else R.string.channel_setup_permission_grant),
                            onClick = { request(DeckPermission.Accessibility) }) { RowChevron() }
                        if (DeckPermission.Assistant.supported(LocalContext.current)) {
                            ListRow(null, tr(R.string.deck_assistant), subtitle = tr(R.string.phone_basic_assistant),
                                detail = tr(if (assistant) R.string.deck_assistant_set else R.string.deck_assistant_unset),
                                onClick = { request(DeckPermission.Assistant) }) { RowChevron() }
                        }
                    }
                }
                if (status.builtinShell == BuiltinShellStatus.Connecting) {
                    FooterNote(tr(R.string.setup_permission_phone_connecting), Modifier.padding(top = 12.dp))
                }
                FooterNote(tr(R.string.setup_permission_phone_recovery), Modifier.padding(vertical = 12.dp))
            }
            DeckButton(tr(if (ready) R.string.phone_setup_continue else R.string.first_run_phone_later), onEnter,
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).testTag("channel-setup-enter"))
        }
    }
}
