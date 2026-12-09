package com.meixu6693.dshdeck.setup.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.cap.phone.PhoneServices
import com.meixu6693.dshdeck.cap.phone.setup.DeveloperSettings
import com.meixu6693.dshdeck.cap.phone.setup.PairingNotifier
import com.meixu6693.dshdeck.core.device.shell.BuiltinShellStatus
import com.meixu6693.dshdeck.i18n.AppLanguage
import com.meixu6693.dshdeck.i18n.tr
import com.meixu6693.dshdeck.settings.AccessibilityState
import com.meixu6693.dshdeck.settings.DeckPermission
import com.meixu6693.dshdeck.settings.DeckPermissionGroup
import com.meixu6693.dshdeck.settings.DeckPermissionRequests
import com.meixu6693.dshdeck.settings.DeckPermissionRow
import com.meixu6693.dshdeck.settings.DeckPermissions
import com.meixu6693.dshdeck.settings.Prerequisites
import com.meixu6693.dshdeck.settings.SystemStatusMonitor
import com.meixu6693.dshdeck.settings.ui.Fix
import com.meixu6693.dshdeck.settings.ui.PhoneSetupScreen
import com.meixu6693.dshdeck.task.TaskService
import com.meixu6693.dshdeck.ui.components.DeckButton
import com.meixu6693.dshdeck.ui.components.FooterNote
import com.meixu6693.dshdeck.ui.components.GroupCard
import com.meixu6693.dshdeck.ui.components.GroupLabel
import com.meixu6693.dshdeck.ui.components.ListRow
import com.meixu6693.dshdeck.ui.components.PageBackground
import com.meixu6693.dshdeck.ui.components.RowChevron
import com.meixu6693.dshdeck.ui.components.RowValue
import com.meixu6693.dshdeck.ui.components.TopBar
import com.meixu6693.dshdeck.ui.components.ValueTone
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckType
import com.meixu6693.dshdeck.ui.theme.animationsOff
import com.meixu6693.dshdeck.ui.theme.appearanceDark
import com.meixu6693.dshdeck.ui.theme.systemBarsFor
import kotlinx.coroutines.launch

class SetupPermissionsActivity : ComponentActivity() {
    companion object {
        private const val EXTRA_PHONE_SETUP = "phone_setup"

        internal fun intent(context: Context, phoneSetup: Boolean = false): Intent =
            Intent(context, SetupPermissionsActivity::class.java).putExtra(EXTRA_PHONE_SETUP, phoneSetup)
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val dark = appearanceDark()
            LaunchedEffect(dark) { systemBarsFor(dark) }
            DeckTheme(dark = dark, reduceMotion = animationsOff(this@SetupPermissionsActivity)) {
                SetupPermissionsScreen(
                    onBack = ::finish,
                    startPhoneSetup = intent.getBooleanExtra(EXTRA_PHONE_SETUP, false),
                )
            }
        }
    }
}

/** Shared by first run and Deck settings. Permission actions run only when selected. */
@Composable
internal fun SetupPermissionsScreen(
    onEnter: (() -> Unit)? = null,
    onBack: (() -> Unit)? = null,
    runtimeVersion: String? = null,
    startPhoneSetup: Boolean = false,
) {
    val context = LocalContext.current
    val app = context.applicationContext
    val phone = remember(app) { PhoneServices.of(app) }
    val monitor = remember(phone) { SystemStatusMonitor(app, phone.shellControl) }
    val status by monitor.status.collectAsState()
    val scope = rememberCoroutineScope()
    var showPhoneSetup by rememberSaveable {
        mutableStateOf(startPhoneSetup && status.sdkInt >= Prerequisites.MIN_SDK)
    }
    val scroll = rememberScrollState()
    var refreshCount by remember { mutableStateOf(0) }
    fun refresh() {
        monitor.refresh()
        refreshCount++
    }
    val runtimeRequest = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }
    val requests = remember(context, runtimeRequest) {
        // 首启引导页只做系统权限；手机助手相关引导已在 Web 设置页。
        DeckPermissionRequests(context, { runtimeRequest.launch(it) })
    }
    val rows = remember(context, status, refreshCount) { DeckPermissions.read(context) }

    DisposableEffect(monitor) {
        monitor.start()
        onDispose { monitor.stop() }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh() }

    if (showPhoneSetup) {
        PhoneSetupScreen(status, repair = false, onFix = { fix ->
            when (fix) {
                Fix.OpenAccessibility -> requests.request(DeckPermission.Accessibility)
                Fix.AllowNotifications -> requests.request(DeckPermission.Notifications)
                Fix.OpenAppInfo -> requests.openAppDetails()
                Fix.OpenAboutPhone -> requests.openSettings(DeveloperSettings.aboutPhone())
                Fix.OpenDeveloperOptions -> requests.openSettings(DeveloperSettings.developerOptionsPage())
                Fix.OpenUsbDebugging -> requests.openSettings(DeveloperSettings.usbDebuggingPage())
                Fix.OpenWirelessDebugging -> requests.openSettings(DeveloperSettings.wirelessDebuggingPage())
                Fix.OpenWifi -> requests.openSettings(DeveloperSettings.wifiPage())
                Fix.OpenPairingChannel -> requests.openNotificationChannel(PairingNotifier.ensureChannel(context).id)
                Fix.OpenAttentionChannel -> requests.openNotificationChannel(TaskService.CHANNEL_ATTENTION)
                Fix.OpenResultChannel -> requests.openNotificationChannel(TaskService.CHANNEL_RESULT)
                Fix.RetryPhoneHelper -> { scope.launch { phone.shellControl.retry() } }
                else -> Unit
            }
        }, onClose = { showPhoneSetup = false })
        return
    }

    PageBackground {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.navigationBars)) {
            TopBar(
                tr(R.string.channel_setup_permissions_title),
                left = if (onBack != null) DeckIcons.Back else null,
                onLeft = { onBack?.invoke() },
                leftLabel = tr(R.string.back),
            )
            Column(Modifier.weight(1f).verticalScroll(scroll).padding(horizontal = 16.dp)) {
                if (onEnter != null) {
                    Text(
                        tr(R.string.channel_setup_ready), Modifier.padding(top = 12.dp),
                        style = DeckType.Title, color = DeckTheme.colors.ink,
                    )
                    if (runtimeVersion != null) {
                        Text(
                            tr(R.string.channel_setup_ready_help, runtimeVersion), Modifier.padding(top = 4.dp),
                            style = DeckType.Caption, color = DeckTheme.colors.ink2,
                        )
                    }
                }
                Text(
                    tr(R.string.setup_permission_intro), Modifier.padding(top = 8.dp, bottom = 12.dp),
                    style = DeckType.Value, color = DeckTheme.colors.ink2,
                )

                DeckPermissionGroup.entries.forEachIndexed { groupIndex, group ->
                    GroupLabel(tr(group.title), Modifier.padding(top = if (groupIndex == 0) 0.dp else 12.dp))
                    GroupCard {
                        rows.filter { it.permission.group == group }.forEachIndexed { index, row ->
                            PermissionRow(row, first = index == 0) { requests.request(row.permission) }
                        }
                    }
                    if (group == DeckPermissionGroup.Phone) {
                        if (status.sdkInt < Prerequisites.MIN_SDK) {
                            FooterNote(tr(R.string.setup_permission_phone_unsupported), Modifier.padding(top = 8.dp))
                        } else {
                            if (status.builtinShell != BuiltinShellStatus.Running) {
                                FooterNote(tr(R.string.setup_permission_phone_recovery), Modifier.padding(top = 8.dp))
                            }
                            if (status.restrictedSettings && status.accessibility == AccessibilityState.Off) {
                                GroupCard(Modifier.padding(top = 8.dp)) {
                                    ListRow(
                                        icon = DeckIcons.Gear,
                                        title = tr(R.string.setup_permission_app_info),
                                        subtitle = tr(R.string.setup_permission_accessibility_restricted),
                                        onClick = requests::openAppDetails,
                                        trailing = { RowChevron() },
                                    )
                                }
                            }
                        }
                    }
                }
                if (onEnter != null) {
                    FooterNote(tr(R.string.setup_permission_after_install), Modifier.padding(top = 16.dp))
                }
            }

            if (onEnter != null) {
                DeckButton(
                    tr(R.string.channel_setup_enter), onEnter,
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).testTag("channel-setup-enter"),
                )
            }
        }
    }
}

@Composable
private fun PermissionRow(row: DeckPermissionRow, first: Boolean, action: () -> Unit) {
    val icon = when (row.permission) {
        DeckPermission.Notifications, DeckPermission.NotificationAccess -> DeckIcons.Bell
        DeckPermission.Battery -> DeckIcons.Power
        DeckPermission.Overlay -> DeckIcons.Screens
        DeckPermission.Accessibility -> DeckIcons.Eye
        DeckPermission.PhoneHelper -> DeckIcons.Terminal
        DeckPermission.InstalledApps -> DeckIcons.Apps
        DeckPermission.Microphone -> DeckIcons.Mic
        DeckPermission.Camera -> DeckIcons.Camera
    }
    ListRow(
        icon = icon,
        title = tr(row.permission.title),
        subtitle = tr(row.detail),
        modifier = Modifier.testTag(
            if (row.permission == DeckPermission.PhoneHelper) "setup-phone-connection"
            else "deck-permission-${row.permission.key}",
        ),
        first = first,
        onClick = action,
        trailing = {
            RowValue(tr(row.status), if (row.enabled) ValueTone.Ok else ValueTone.Link)
            RowChevron()
        },
    )
}
