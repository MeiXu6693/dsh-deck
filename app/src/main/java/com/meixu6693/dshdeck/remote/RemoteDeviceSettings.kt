package com.meixu6693.dshdeck.remote

import android.content.Intent
import com.meixu6693.dshdeck.cap.phone.a11y.ScreenAccessibility
import com.meixu6693.dshdeck.harness.PhoneControlSettings
import com.meixu6693.dshdeck.setup.ui.SetupPermissionsActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.webkit.JavaScriptReplyProxy
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.cap.phone.PhoneServices
import com.meixu6693.dshdeck.files.ui.DeviceDirectoriesActivity
import com.meixu6693.dshdeck.settings.DeckPermission
import com.meixu6693.dshdeck.settings.DeckPermissionRequests
import com.meixu6693.dshdeck.settings.DeckPermissions
import com.meixu6693.dshdeck.settings.FeatureFlags
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

internal fun phoneServiceReady(activity: RemoteActivity) =
    ScreenAccessibility.instance.value != null &&
        PhoneServices.of(activity)?.hub?.shell?.value?.asBinder()?.isBinderAlive == true

/** Device preferences only. The host never receives the local shell bridge or directory contents. */
internal class RemoteDeviceSettings(private val activity: RemoteActivity, private val current: () -> Boolean) {
    private val flags = FeatureFlags.get(activity)
    private val permissions = DeckPermissionRequests(activity) { }
    private var port: JavaScriptReplyProxy? = null

    fun reset() { port = null }

    fun refresh() {
        val channel = port ?: return
        if (!current()) return
        val rows = JSONArray()
        DeckPermissions.read(activity).filter {
            it.permission == DeckPermission.Notifications || it.permission == DeckPermission.Battery
        }.forEach {
            rows.put(JSONObject().put("key", it.permission.key)
                .put("status", activity.getString(it.status)).put("detail", activity.getString(it.detail)))
        }
        val data = JSONObject().put("permissionGroups", JSONArray().put(JSONObject().put("rows", rows)))
            .put("previewAutoHide", flags.previewAutoHide())
            .put("volumeKeyDarkScreen", flags.volumeKeyDarkScreen())
            .put("location", activity.hostName)
            .put("phone", activity.getString(if (phoneServiceReady(activity)) R.string.phone_control_available
                else R.string.phone_control_setup_required))
            .put("operationScreen", PhoneControlSettings.get(activity).operationScreen)
            .put("version", BuildConfig.VERSION_NAME)
            .put("runtimeAvailable", false)
        runCatching { channel.postMessage(data.toString()) }
    }

    fun receive(command: String, reply: JavaScriptReplyProxy) {
        if (command == "read") {
            port = reply
            refresh()
            return
        }
        if (!current() || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val label = when (command) {
            "permissions" -> R.string.remote_permissions
            "appUpdate" -> R.string.remote_updating_app
            "main" -> R.string.remote_screen_main
            "secondary" -> R.string.remote_screen_secondary
            "notifications" -> DeckPermission.Notifications.title
            "battery" -> DeckPermission.Battery.title
            "details" -> R.string.remote_app_details
            "directories" -> R.string.remote_directories
            "preview:on", "preview:off" -> R.string.remote_autohide
            "volume:on", "volume:off" -> R.string.remote_volume_key
            else -> return
        }
        activity.lifecycleScope.launch {
            val action = when {
                command.endsWith(":on") -> R.string.remote_enable_pref
                command.endsWith(":off") -> R.string.remote_disable_pref
                else -> R.string.remote_open_pref
            }
            val accepted = activity.confirm(activity.getString(R.string.remote_deck_settings),
                if (command in setOf("main", "secondary", "appUpdate")) activity.getString(label)
                else activity.getString(action, activity.getString(label)))
            if (!current() || port !== reply) return@launch
            if (accepted) when (command) {
                "permissions" -> activity.startActivity(SetupPermissionsActivity.intent(activity, phoneSetup = true))
                "appUpdate" -> activity.checkAppUpdate()
                "main", "secondary" -> {
                    activity.revokePhone()
                    PhoneControlSettings.get(activity).setOperationScreen(command)
                }
                "notifications" -> permissions.openTarget(DeckPermission.Notifications)
                "battery" -> permissions.openTarget(DeckPermission.Battery)
                "details" -> permissions.openAppDetails()
                "directories" -> activity.startActivity(Intent(activity, DeviceDirectoriesActivity::class.java))
                "preview:on", "preview:off" -> flags.setPreviewAutoHide(command.endsWith(":on"))
                "volume:on", "volume:off" -> {
                    flags.setVolumeKeyDarkScreen(command == "volume:on")
                    if (command == "volume:on") PhoneServices.of(activity)?.shellManager?.engine?.need()
                }
            }
            refresh()
        }
    }
}
