package com.meixu6693.dshdeck.settings

import android.Manifest
import android.app.role.RoleManager
import android.app.Activity
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.core.app.NotificationManagerCompat
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.a11y.DeckAccessibilityService
import com.meixu6693.dshdeck.cap.phone.PhoneServices
import com.meixu6693.dshdeck.cap.phone.a11y.ScreenAccessibility
import com.meixu6693.dshdeck.core.device.shell.BuiltinShellStatus
import com.meixu6693.dshdeck.proactive.NoticeListenerService

private const val GET_INSTALLED_APPS = "com.android.permission.GET_INSTALLED_APPS"

internal enum class DeckPermissionGroup(@StringRes val title: Int) {
    Background(R.string.setup_permission_background_group),
    Phone(R.string.setup_permission_phone_group),
    Optional(R.string.setup_permission_optional_group),
}

internal enum class DeckPermission(
    val key: String,
    val group: DeckPermissionGroup,
    @StringRes val title: Int,
    @StringRes val detail: Int,
) {
    Notifications("notifications", DeckPermissionGroup.Background,
        R.string.setup_permission_notifications, R.string.setup_permission_notifications_help),
    Battery("battery", DeckPermissionGroup.Background,
        R.string.setup_permission_battery, R.string.setup_permission_battery_help),
    Assistant("assistant", DeckPermissionGroup.Background, R.string.deck_assistant, R.string.deck_assistant),
    Overlay("overlay", DeckPermissionGroup.Phone,
        R.string.channel_setup_permission_overlay, R.string.channel_setup_permission_overlay_help),
    Accessibility("accessibility", DeckPermissionGroup.Phone,
        R.string.channel_setup_permission_accessibility, R.string.channel_setup_permission_accessibility_help),
    PhoneHelper("phoneHelper", DeckPermissionGroup.Phone,
        R.string.setup_permission_phone_connection, R.string.setup_permission_phone_connection_help),
    InstalledApps("installedApps", DeckPermissionGroup.Phone,
        R.string.setup_permission_installed_apps, R.string.setup_permission_installed_apps_help),
    Microphone("microphone", DeckPermissionGroup.Optional,
        R.string.setup_permission_microphone, R.string.setup_permission_microphone_help),
    Camera("camera", DeckPermissionGroup.Optional,
        R.string.setup_permission_camera, R.string.setup_permission_camera_help),
    NotificationAccess("notificationListener", DeckPermissionGroup.Optional,
        R.string.setup_permission_notification_access, R.string.setup_permission_notification_access_help),
    ;

    fun supported(context: Context): Boolean = when (this) {
        Assistant -> context.getSystemService(RoleManager::class.java)?.isRoleAvailable(RoleManager.ROLE_ASSISTANT) == true
        Accessibility, PhoneHelper -> Build.VERSION.SDK_INT >= Prerequisites.MIN_SDK
        InstalledApps -> try {
            context.packageManager.getPermissionInfo(GET_INSTALLED_APPS, 0).packageName == "com.lbe.security.miui"
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
        else -> true
    }

    companion object {
        fun fromKey(key: String): DeckPermission? = entries.firstOrNull { it.key == key }
    }
}

internal data class DeckPermissionRow(
    val permission: DeckPermission,
    val enabled: Boolean,
    @StringRes val status: Int = if (enabled) R.string.channel_setup_permission_granted else R.string.channel_setup_permission_grant,
    @StringRes val detail: Int = permission.detail,
)

/** The permission catalogue and Android status used by onboarding and the DSH settings page. */
internal object DeckPermissions {
    fun assistantHeld(context: Context) = runCatching {
        context.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT)
    }.getOrDefault(false)

    fun granted(context: Context, permission: String): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    fun notificationsAllowed(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java).areNotificationsEnabled() &&
            NotificationPermission.mayPostWithoutPrompt(context)

    fun accessibilityState(context: Context): AccessibilityState {
        if (ScreenAccessibility.instance.value != null) return AccessibilityState.On
        val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty().split(':').mapNotNull { ComponentName.unflattenFromString(it.trim()) }
        val service = ComponentName(context, DeckAccessibilityService::class.java)
        return if (service in enabled) AccessibilityState.EnabledNotRunning else AccessibilityState.Off
    }

    fun groups(context: Context): org.json.JSONArray {
        val resources = com.meixu6693.dshdeck.i18n.AppLanguage.resources(context)
        val permissionRows = read(context).filter { it.permission != DeckPermission.PhoneHelper }
        return org.json.JSONArray(DeckPermissionGroup.entries.map { group ->
            org.json.JSONObject()
                .put("title", resources.getString(group.title))
                .put("rows", org.json.JSONArray(permissionRows.filter { it.permission.group == group }.map { row ->
                    org.json.JSONObject()
                        .put("key", row.permission.key)
                        .put("title", resources.getString(row.permission.title))
                        .put("detail", resources.getString(row.detail))
                        .put("status", resources.getString(row.status))
                        .put("enabled", row.enabled)
                }))
        })
    }

    fun read(context: Context): List<DeckPermissionRow> = DeckPermission.entries
        .filter { it.supported(context) }.map { permission ->
            when (permission) {
                DeckPermission.Notifications -> DeckPermissionRow(permission, notificationsAllowed(context))
                DeckPermission.Battery -> DeckPermissionRow(
                    permission,
                    context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName),
                )
                DeckPermission.Overlay -> DeckPermissionRow(permission, Settings.canDrawOverlays(context))
                DeckPermission.Assistant -> {
                    val held = assistantHeld(context)
                    DeckPermissionRow(permission, held, if (held) R.string.deck_assistant_set else R.string.deck_assistant_unset)
                }
                DeckPermission.Accessibility -> {
                    val state = accessibilityState(context)
                    val detail = if (state == AccessibilityState.EnabledNotRunning) R.string.setup_permission_accessibility_restart
                        else permission.detail
                    DeckPermissionRow(permission, state == AccessibilityState.On, detail = detail)
                }
                DeckPermission.PhoneHelper -> {
                    val phone = PhoneServices.of(context).shellControl
                    val connected = phone.status.value == BuiltinShellStatus.Running
                    val status = when {
                        connected -> R.string.setup_permission_phone_connected
                        phone.status.value == BuiltinShellStatus.Connecting -> R.string.setup_permission_phone_connecting
                        phone.shizukuStart -> R.string.setup_permission_phone_shizuku_ready
                        else -> R.string.setup_permission_phone_configure
                    }
                    DeckPermissionRow(permission, connected, status)
                }
                DeckPermission.InstalledApps -> DeckPermissionRow(permission, granted(context, GET_INSTALLED_APPS))
                DeckPermission.Microphone -> DeckPermissionRow(permission, granted(context, Manifest.permission.RECORD_AUDIO))
                DeckPermission.Camera -> DeckPermissionRow(permission, granted(context, Manifest.permission.CAMERA))
                DeckPermission.NotificationAccess -> DeckPermissionRow(
                    permission, context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context),
                )
            }
        }
}

/** Dispatches a selected row to its Android permission prompt or system settings. */
internal class DeckPermissionRequests(
    private val context: Context,
    private val requestRuntime: (String) -> Unit,
) {
    private val packageUri get() = Uri.fromParts("package", context.packageName, null)
    private val appDetails get() = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
    private val notificationSettings get() = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    private val prefs get() = context.getSharedPreferences("setup_permissions", Context.MODE_PRIVATE)

    fun request(permission: DeckPermission) {
        if (!permission.supported(context)) return
        when (permission) {
            DeckPermission.Notifications -> requestOrOpenSettings(
                Manifest.permission.POST_NOTIFICATIONS, listOf(notificationSettings, appDetails),
                supportsRequest = NotificationPermission.canRequest(context),
            )
            DeckPermission.Battery -> openSettings(listOf(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), appDetails))
            DeckPermission.Overlay -> openSettings(listOf(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, packageUri),
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION), appDetails,
            ))
            DeckPermission.Assistant -> openAssistant()
            DeckPermission.Accessibility -> openSettings(listOf(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS), Intent(Settings.ACTION_SETTINGS)))
            // 手机助手没有单一系统页：Web 设置页把它拆成无障碍/Shizuku 两行，就地处理。
            DeckPermission.PhoneHelper -> Unit
            DeckPermission.InstalledApps -> requestOrOpenSettings(GET_INSTALLED_APPS)
            DeckPermission.Microphone -> requestOrOpenSettings(Manifest.permission.RECORD_AUDIO)
            DeckPermission.Camera -> requestOrOpenSettings(Manifest.permission.CAMERA)
            DeckPermission.NotificationAccess -> openNotificationAccess()
        }
    }

    /**
     * Web 设置页的「去开启」：只发起系统 Intent（或运行时权限请求），
     * 不再打开 App 的权限引导页。手机助手没有对应系统页，返回 false 由页面就地展开。
     */
    fun openTarget(permission: DeckPermission): Boolean {
        if (!permission.supported(context)) return false
        when (permission) {
            DeckPermission.Notifications -> openSettings(listOf(notificationSettings, appDetails))
            DeckPermission.Battery -> openSettings(listOf(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), appDetails))
            DeckPermission.Overlay -> openSettings(listOf(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, packageUri),
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION), appDetails,
            ))
            DeckPermission.Assistant -> openAssistant()
            DeckPermission.Accessibility -> openSettings(listOf(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS), Intent(Settings.ACTION_SETTINGS)))
            DeckPermission.InstalledApps, DeckPermission.Microphone, DeckPermission.Camera -> request(permission)
            DeckPermission.NotificationAccess -> openNotificationAccess()
            DeckPermission.PhoneHelper -> return false
        }
        return true
    }

    // A role request can finish without showing a picker. Always open Settings,
    // including when Deck is already selected and the user wants to change it.
    private fun openAssistant() = openSettings(listOf(
        Intent(Settings.ACTION_VOICE_INPUT_SETTINGS),
        Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
        Intent(Settings.ACTION_SETTINGS),
    ))

    fun openAppDetails() = openSettings(listOf(appDetails))

    fun openNotificationChannel(id: String) {
        val intent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, id)
        openSettings(listOf(intent, notificationSettings, appDetails))
    }

    fun openSettings(intents: List<Intent>) {
        for (intent in intents) {
            try {
                context.startActivity(intent)
                return
            } catch (_: ActivityNotFoundException) {
            } catch (_: SecurityException) {
            }
        }
        Toast.makeText(context, R.string.setup_permission_settings_unavailable, Toast.LENGTH_SHORT).show()
    }

    private fun requestOrOpenSettings(
        permission: String,
        fallback: List<Intent> = listOf(appDetails),
        supportsRequest: Boolean = true,
    ) {
        val key = if (permission == Manifest.permission.POST_NOTIFICATIONS) "notification_requested" else permission
        val mayAsk = !prefs.getBoolean(key, false) ||
            (context as? Activity)?.shouldShowRequestPermissionRationale(permission) == true
        if (supportsRequest && !DeckPermissions.granted(context, permission) && mayAsk) {
            prefs.edit().putBoolean(key, true).apply()
            requestRuntime(permission)
        } else {
            openSettings(fallback)
        }
    }

    private fun openNotificationAccess() {
        val detail = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
                Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                ComponentName(context, NoticeListenerService::class.java).flattenToString(),
            )
        } else null
        openSettings(listOfNotNull(detail, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS), appDetails))
    }
}
