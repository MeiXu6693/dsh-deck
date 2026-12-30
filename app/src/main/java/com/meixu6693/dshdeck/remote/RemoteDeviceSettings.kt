package com.meixu6693.dshdeck.remote

import com.meixu6693.dshdeck.harness.PhoneControlSettings
import androidx.lifecycle.Lifecycle
import androidx.webkit.JavaScriptReplyProxy
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.cap.phone.PhoneServices
import com.meixu6693.dshdeck.settings.DeckPermission
import com.meixu6693.dshdeck.settings.DeckPermissionRequests
import org.json.JSONObject

internal fun phoneServiceReady(activity: android.content.Context) =
    PhoneControlSettings.get(activity).webTools().isNotEmpty()

/** Device preferences only. The host never receives the local shell bridge or directory contents. */
internal class RemoteDeviceSettings(
    private val connection: RemoteConnection,
    private val page: RemoteDshWeb,
    private val current: () -> Boolean,
) {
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
        val data = connections(activity).snapshot()
            .put("location", page.name)
            .put("deckUpdates", page.updates.snapshot())
            .put("runtimeAvailable", false)
        runCatching { channel.postMessage(data.toString()) }
    }

    fun changeSwitch(command: String, reply: JavaScriptReplyProxy) {
        val activity = connection.ui ?: return
        if (!current() || reply !== port || !activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        when (command) {
            "update:plugin", "update:apk", "update:all" -> return page.updates.start(command.substringAfter(':'))
            "terminal:off", "terminal:helper", "terminal:root" -> {
                if (!connections(activity).setTerminal(command.substringAfter(':')))
                    activity.toast(activity.getString(R.string.remote_source_failed))
            }
            "wireless:on", "wireless:off", "shizuku:on", "shizuku:off", "root:on", "root:off",
            "basic:on", "basic:off" -> {
                val result = JSONObject(connections(activity).setPhoneSource(command.substringBefore(':'), command.endsWith(":on")))
                if (!result.optBoolean("ok")) activity.toast(activity.getString(R.string.remote_source_failed))
                else {
                    connection.revokePhone()
                    if (phoneServiceReady(activity) || PhoneControlSettings.get(activity).terminal.value != "off")
                        connection.refreshPhone()
                }
            }
            "main", "secondary" -> {
                connection.revokePhone()
                PhoneControlSettings.get(activity).setOperationScreen(command)
                connection.refreshPhone()
            }
            "details" -> permissions(activity).openAppDetails()
            "floatingWindows:on", "floatingWindows:off", "floatingVisible:on", "floatingVisible:off",
            "previewVisible:on", "previewVisible:off", "previewOutside:on", "previewOutside:off",
            "previewAutoHide:on", "previewAutoHide:off", "preview:on", "preview:off" -> {
                val key = command.substringBefore(':').let { if (it == "preview") "previewAutoHide" else it }
                if (!connections(activity).setFloatingPreference(key, command.endsWith(":on")))
                    activity.toast(activity.getString(R.string.remote_source_failed))
            }
            "vendorWake:on", "vendorWake:off", "voiceAutoSubmit:on", "voiceAutoSubmit:off" ->
                return connections(activity).requestVoiceSetting(
                    command.substringBefore(':'), command.endsWith(":on"),
                    { current() && reply === port && connection.ui === activity && connection.foreground },
                    ::refresh,
                )
            "volume:on", "volume:off" -> connections(activity).setVolumeKeyDarkScreen(command == "volume:on")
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
