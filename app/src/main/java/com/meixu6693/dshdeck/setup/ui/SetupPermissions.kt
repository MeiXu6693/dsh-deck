package com.meixu6693.dshdeck.setup.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.meixu6693.dshdeck.cap.phone.PhoneServices
import com.meixu6693.dshdeck.cap.phone.setup.DeveloperSettings
import com.meixu6693.dshdeck.cap.phone.setup.PairingNotifier
import com.meixu6693.dshdeck.i18n.AppLanguage
import com.meixu6693.dshdeck.settings.DeckPermission
import com.meixu6693.dshdeck.settings.DeckPermissionRequests
import com.meixu6693.dshdeck.settings.SystemStatusMonitor
import com.meixu6693.dshdeck.settings.ui.Fix
import com.meixu6693.dshdeck.settings.ui.PhoneSetupScreen
import com.meixu6693.dshdeck.task.TaskService
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.animationsOff
import com.meixu6693.dshdeck.ui.theme.appearanceDark
import com.meixu6693.dshdeck.ui.theme.systemBarsFor
import kotlinx.coroutines.launch

class SetupPermissionsActivity : ComponentActivity() {
    companion object {
        internal fun wirelessIntent(context: Context): Intent =
            Intent(context, SetupPermissionsActivity::class.java)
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
                SetupAccessScreen(onBack = ::finish)
            }
        }
    }
}

/** Only onboarding and explicit pairing use a native setup flow. */
@Composable
internal fun SetupAccessScreen(
    onEnter: (() -> Unit)? = null,
    onBack: (() -> Unit)? = null,
    assistant: Boolean = false,
) {
    val context = LocalContext.current
    val app = context.applicationContext
    val phone = remember(app) { PhoneServices.of(app) }
    val monitor = remember(phone) { SystemStatusMonitor(app, phone.shellControl) }
    val status by monitor.status.collectAsState()
    val scope = rememberCoroutineScope()
    fun refresh() = monitor.refresh()
    val runtimeRequest = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }
    val requests = remember(context, runtimeRequest) {
        DeckPermissionRequests(context, { runtimeRequest.launch(it) })
    }

    if (assistant && onBack != null && onEnter != null) {
        FirstRunAssistant(onBack, onEnter) { requests.request(DeckPermission.Assistant) }
        return
    }
    DisposableEffect(monitor) {
        monitor.start()
        onDispose { monitor.stop() }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh() }

    val onFix: (Fix) -> Unit = { fix ->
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
    }

    if (onEnter != null) {
        FirstRunPhoneSetup(status, onFix, onEnter, requests::request)
        return
    }
    PhoneSetupScreen(status, repair = false, onFix = onFix, wirelessOnly = true) {
        onBack?.invoke()
    }
}
