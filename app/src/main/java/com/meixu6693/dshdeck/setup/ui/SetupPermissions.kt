package com.meixu6693.dshdeck.setup.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.cap.phone.PhoneServices
import com.meixu6693.dshdeck.cap.phone.setup.DeveloperSettings
import com.meixu6693.dshdeck.i18n.tr
import com.meixu6693.dshdeck.settings.AccessibilityState
import com.meixu6693.dshdeck.settings.SystemStatusMonitor
import com.meixu6693.dshdeck.ui.components.FooterNote
import com.meixu6693.dshdeck.ui.components.GroupCard
import com.meixu6693.dshdeck.ui.components.GroupLabel
import com.meixu6693.dshdeck.ui.components.ListRow
import com.meixu6693.dshdeck.ui.components.RowChevron
import com.meixu6693.dshdeck.ui.components.RowValue
import com.meixu6693.dshdeck.ui.components.ValueTone
import com.meixu6693.dshdeck.ui.theme.DeckIcons

/** 首启页上和下载并行的三项会话级权限;麦克风、相机、定位这类用到时再申请,不在这里。 */
internal data class SetupPermissionState(
    val overlay: Boolean,
    val accessibility: Boolean,
    val wirelessDebugging: Boolean,
    val wirelessDebuggingMissing: Boolean,
) {
    val coreGranted: Boolean get() = overlay && accessibility && wirelessDebugging

    val missing: Int get() = listOf(overlay, accessibility, wirelessDebugging).count { !it }
}

/** 实时读三项权限的状态:系统设置里改完回到页面(Lifecycle ON_RESUME)就刷新。 */
@Composable
internal fun rememberSetupPermissions(): SetupPermissionState {
    val context = LocalContext.current.applicationContext
    val services = remember(context) { PhoneServices.of(context) }
    val monitor = remember(context, services) { SystemStatusMonitor(context, services.shellControl) }
    val status by monitor.status.collectAsState()
    var overlay by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    DisposableEffect(monitor) {
        monitor.start()
        onDispose { monitor.stop() }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        monitor.refresh()
        overlay = Settings.canDrawOverlays(context)
    }
    return SetupPermissionState(
        overlay = overlay,
        accessibility = status.accessibility == AccessibilityState.On,
        wirelessDebugging = status.wirelessDebugging,
        wirelessDebuggingMissing = status.wirelessDebuggingMissing,
    )
}

/** 引导页的权限卡:点一行去系统设置开,回来状态自动更新。 */
@Composable
internal fun SetupPermissionsCard(state: SetupPermissionState, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    GroupLabel(tr(R.string.channel_setup_permissions_title), modifier)
    GroupCard {
        PermissionRow(
            DeckIcons.Screens, tr(R.string.channel_setup_permission_overlay),
            tr(R.string.channel_setup_permission_overlay_help), state.overlay, first = true,
        ) { openOverlaySettings(context) }
        PermissionRow(
            DeckIcons.Eye, tr(R.string.channel_setup_permission_accessibility),
            tr(R.string.channel_setup_permission_accessibility_help), state.accessibility,
        ) { openAccessibilitySettings(context) }
        PermissionRow(
            DeckIcons.Terminal, tr(R.string.channel_setup_permission_wireless),
            if (state.wirelessDebuggingMissing) tr(R.string.channel_setup_permission_wireless_missing)
            else tr(R.string.channel_setup_permission_wireless_help),
            state.wirelessDebugging, enabled = !state.wirelessDebuggingMissing,
        ) { openWirelessDebugging(context) }
    }
    FooterNote(tr(R.string.channel_setup_permissions_note), Modifier.padding(top = 8.dp))
}

@Composable
private fun PermissionRow(
    icon: ImageVector,
    title: String,
    detail: String,
    granted: Boolean,
    first: Boolean = false,
    enabled: Boolean = true,
    action: () -> Unit,
) {
    ListRow(
        icon = icon,
        title = title,
        subtitle = detail,
        first = first,
        onClick = if (enabled) action else null,
        trailing = {
            RowValue(
                if (granted) tr(R.string.channel_setup_permission_granted) else tr(R.string.channel_setup_permission_grant),
                if (granted) ValueTone.Ok else ValueTone.Link,
            )
            if (enabled) RowChevron()
        },
    )
}

private fun openOverlaySettings(context: Context) {
    val pkg = Uri.fromParts("package", context.packageName, null)
    startFirst(
        context,
        listOf(
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg),
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg),
        ),
    )
}

private fun openAccessibilitySettings(context: Context) {
    startFirst(context, listOf(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS), Intent(Settings.ACTION_SETTINGS)))
}

private fun openWirelessDebugging(context: Context) {
    startFirst(context, DeveloperSettings.wirelessDebuggingPage())
}

/** 依次试,第一个能打开的就用:各家系统设置页不一定都认同一个入口。 */
private fun startFirst(context: Context, intents: List<Intent>): Boolean {
    for (intent in intents) {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return true
        } catch (_: ActivityNotFoundException) {
        } catch (_: SecurityException) {
        }
    }
    return false
}
