package com.meixu6693.dshdeck.remote

import com.meixu6693.dshdeck.cap.phone.a11y.ScreenAccessibility
import com.meixu6693.dshdeck.harness.PhoneControlSettings
import androidx.lifecycle.Lifecycle
import androidx.webkit.JavaScriptReplyProxy
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.cap.phone.PhoneServices
import com.meixu6693.dshdeck.settings.DeckPermission
import com.meixu6693.dshdeck.settings.DeckPermissionRequests
import com.meixu6693.dshdeck.settings.DeckPermissions
import com.meixu6693.dshdeck.settings.FeatureFlags
import org.json.JSONObject

internal fun phoneServiceReady(activity: android.content.Context) =
    ScreenAccessibility.instance.value != null &&
        PhoneServices.of(activity)?.hub?.shell?.value?.asBinder()?.isBinderAlive == true

/** Device preferences only. The host never receives the local shell bridge or directory contents. */
internal class RemoteDeviceSettings(
    private val connection: RemoteConnection,
    private val page: RemoteDshWeb,
    private val current: () -> Boolean,
) {
    private val flags = FeatureFlags.get(connection)
    private fun permissions(activity: RemoteActivity) =
        DeckPermissionRequests(activity, activity::requestDevicePermission)

    private fun connections(activity: RemoteActivity) =
        com.meixu6693.dshdeck.webshell.PhoneConnectionSettings(activity, { permissions(activity) }) {
            if (current() && connection.ui === activity && connection.foreground) it()
        }
    private var port: JavaScriptReplyProxy? = null

    fun reset() { port = null }

    fun refresh() {
        val channel = port ?: return
        val activity = connection.ui ?: return
        if (!current()) return
        val data = JSONObject().put("permissionGroups", DeckPermissions.groups(activity))
            .put("previewAutoHide", flags.previewAutoHide())
            .put("volumeKeyDarkScreen", flags.volumeKeyDarkScreen())
            .put("location", page.name)
            .put("phone", activity.getString(if (phoneServiceReady(activity)) R.string.phone_control_available
                else R.string.phone_control_setup_required))
            .also { connections(activity).populate(it) }
            .put("phoneControl", JSONObject().put("ready", phoneServiceReady(activity)))
            .put("androidTerminal", PhoneControlSettings.get(activity).terminal.value)
            .put("deckUpdates", page.updates.snapshot())
            .put("version", BuildConfig.VERSION_NAME)
            .put("dailyUsage", true)
            .put("runtimeAvailable", false)
        runCatching { channel.postMessage(data.toString()) }
    }

    fun changeSwitch(command: String, reply: JavaScriptReplyProxy) {
        val activity = connection.ui ?: return
        if (!current() || reply !== port || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        when (command) {
            "update:plugin", "update:apk", "update:all" -> return page.updates.start(command.substringAfter(':'))
            "terminal:off", "terminal:helper", "terminal:root" -> {
                val mode = command.substringAfter(':')
                if (mode != "root" || PhoneServices.of(activity).shellManager.root.state.value.enabled) {
                    PhoneControlSettings.get(activity).setTerminal(mode)
                }
            }
            "wireless:on", "wireless:off", "shizuku:on", "shizuku:off", "root:on", "root:off" -> {
                val result = JSONObject(connections(activity).setPhoneSource(command.substringBefore(':'), command.endsWith(":on")))
                if (!result.optBoolean("ok")) activity.toast(activity.getString(R.string.remote_source_failed))
            }
            "main", "secondary" -> {
                connection.revokePhone()
                PhoneControlSettings.get(activity).setOperationScreen(command)
                connection.refreshPhone()
            }
            "details" -> permissions(activity).openAppDetails()
            "preview:on", "preview:off" -> flags.setPreviewAutoHide(command.endsWith(":on"))
            "volume:on", "volume:off" -> {
                flags.setVolumeKeyDarkScreen(command == "volume:on")
                if (command == "volume:on") PhoneServices.of(activity)?.shellManager?.engine?.need()
            }
            else -> permissions(activity).openTarget(DeckPermission.fromKey(command) ?: return)
        }
        refresh()
    }

    fun receive(command: String, reply: JavaScriptReplyProxy) {
        if (command == "read") {
            port = reply
            refresh()
            return
        }
        val activity = connection.ui ?: return
        if (!current() || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        if (port !== reply) return
        when (command) {
            "checkUpdates" -> return page.updates.check()
            "phoneStatus" -> {
                PhoneServices.of(activity).shellManager.refreshShizukuAsync()
                refresh()
                return
            }
        }
    }
}
