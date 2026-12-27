package com.meixu6693.dshdeck.webshell

import android.app.Activity
import com.meixu6693.dshdeck.core.device.shell.HelperSource
import com.meixu6693.dshdeck.cap.phone.setup.PairingNotifier
import com.meixu6693.dshdeck.core.device.shell.PairingChannelHealth
import com.meixu6693.dshdeck.setup.ui.SetupPermissionsActivity
import com.meixu6693.dshdeck.settings.DeckPermissionRequests
import com.meixu6693.dshdeck.settings.DeckPermissions
import com.meixu6693.dshdeck.R
import org.json.JSONObject

/** Only the caller can authorize a request. This shared code owns the device settings. */
internal class PhoneConnectionSettings(
    private val activity: Activity,
    private val permissions: () -> DeckPermissionRequests,
    private val bridgeOnShell: (() -> Unit) -> Unit,
) {
    private val deckPermissionRequests get() = permissions()
    private fun phoneActionResult(ok: Boolean, action: String): String =
        JSONObject().put("ok", ok).put("action", action).toString()

    fun startWirelessPairing(phone: com.meixu6693.dshdeck.cap.phone.PhoneServices): String {
        bridgeOnShell {
            if (!DeckPermissions.notificationsAllowed(activity) ||
                PairingNotifier.ensureChannel(activity).health == PairingChannelHealth.Off
            ) {
                activity.startActivity(SetupPermissionsActivity.wirelessIntent(activity))
                return@bridgeOnShell
            }
            phone.pairing.beginWireless()
            deckPermissionRequests.openSettings(
                com.meixu6693.dshdeck.cap.phone.setup.DeveloperSettings.wirelessDebuggingPage(),
            )
        }
        return phoneActionResult(true, "pairing")
    }

    fun setPhoneSource(key: String, on: Boolean): String {
        val source = when (key) {
            "wireless" -> HelperSource.WirelessDebugging
            "shizuku" -> HelperSource.Shizuku
            "root" -> HelperSource.Root
            else -> return phoneActionResult(false, "unknown")
        }
        val phone = com.meixu6693.dshdeck.cap.phone.PhoneServices.of(activity)
        val settings = com.meixu6693.dshdeck.harness.PhoneControlSettings.get(activity)
        if (on && source == HelperSource.Shizuku && !phone.shellManager.shizuku.state.value.installed)
            return phoneActionResult(false, "not_installed")
        if (!on && source == HelperSource.Root && settings.terminal.value == "root") settings.setTerminal("helper")
        phone.shellManager.setSourceEnabled(source, on)
        return when {
            !on -> phoneActionResult(true, "off")
            source == HelperSource.Shizuku -> grantShizuku()
            source == HelperSource.WirelessDebugging && !phone.shellManager.wirelessPaired -> startWirelessPairing(phone)
            else -> phoneActionResult(true, "enabled")
        }
    }

    fun grantShizuku(): String {
        val phone = com.meixu6693.dshdeck.cap.phone.PhoneServices.of(activity)
        val state = phone.shellManager.shizuku.state.value
        if (!state.installed) return phoneActionResult(false, "not_installed")
        if (state.ready) return phoneActionResult(true, "shizuku_ready")
        bridgeOnShell { phone.shellManager.shizuku.openGrantPermissionOrApp(activity) }
        return phoneActionResult(true, if (state.running) "shizuku_permission" else "shizuku_open")
    }

    fun populate(data: JSONObject): JSONObject {
        val resources = com.meixu6693.dshdeck.i18n.AppLanguage.resources(activity)
        val phoneService = com.meixu6693.dshdeck.cap.phone.PhoneServices.of(activity)
        val shizukuText = runCatching {
            val state = phoneService.shellManager.shizuku.state.value
            when {
                state.ready -> "已授权"
                !state.installed -> "未安装"
                !state.running -> "未运行"
                else -> "未授权"
            }
        }.getOrDefault("不可用")
        val wirelessText = runCatching {
            val paired = phoneService.shellManager.wirelessPaired
            val enabled = com.meixu6693.dshdeck.cap.phone.setup.DeveloperSettings
                .wirelessDebugging(activity.contentResolver)
            resources.getString(when {
                paired -> R.string.phone_wireless_paired
                enabled -> R.string.phone_wireless_unpaired
                else -> R.string.phone_wireless_off
            })
        }.getOrDefault("不可用")
        return data
            .put("operationScreen", com.meixu6693.dshdeck.harness.PhoneControlSettings.get(activity).operationScreen)
            .put("phoneSources", org.json.JSONObject()
                .put("wireless", phoneService.shellControl.paired)
                .put("shizuku", phoneService.shellManager.sourceEnabled(HelperSource.Shizuku) && phoneService.shellManager.shizuku.state.value.permissionGranted)
                .put("root", phoneService.shellManager.root.state.value.enabled)
                .put("rootPending", phoneService.shellManager.root.state.value.startGrant == com.meixu6693.dshdeck.core.device.shell.RootGrant.Pending))
            .put("rootHint", resources.getString(phoneService.shellManager.root.state.value.startHint))
            .put("shizuku", shizukuText)
            .put("wireless", wirelessText)
            .put("phoneAuth", true)
    }
}
