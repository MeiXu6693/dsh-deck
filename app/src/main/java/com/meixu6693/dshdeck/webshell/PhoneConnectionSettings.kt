package com.meixu6693.dshdeck.webshell

import android.app.AlertDialog
import androidx.activity.ComponentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.cap.phone.PhoneServices
import com.meixu6693.dshdeck.cap.phone.a11y.BasicScreen
import com.meixu6693.dshdeck.harness.PhoneControlSettings
import com.meixu6693.dshdeck.settings.FeatureFlags
import com.meixu6693.dshdeck.core.device.shell.HelperSource
import com.meixu6693.dshdeck.cap.phone.setup.PairingNotifier
import com.meixu6693.dshdeck.core.device.shell.PairingChannelHealth
import com.meixu6693.dshdeck.setup.ui.SetupPermissionsActivity
import com.meixu6693.dshdeck.settings.DeckPermission
import com.meixu6693.dshdeck.settings.DeckPermissionRequests
import com.meixu6693.dshdeck.settings.DeckPermissions
import com.meixu6693.dshdeck.R
import org.json.JSONObject

/** Only the caller can authorize a request. This shared code owns the device settings. */
internal class PhoneConnectionSettings(
    private val activity: ComponentActivity,
    private val permissions: () -> DeckPermissionRequests,
    private val bridgeOnShell: (() -> Unit) -> Unit,
) {
    private val deckPermissionRequests get() = permissions()
    private val flags get() = FeatureFlags.get(activity)
    private val settings get() = PhoneControlSettings.get(activity)

    fun setFloatingPreference(key: String, on: Boolean): Boolean = when (key) {
        "floatingWindows" -> flags.setFloatingWindows(on)
        "floatingVisible" -> flags.setFloatingVisible(on)
        "previewVisible" -> flags.setPreviewVisible(on)
        "previewOutside" -> flags.setPreviewOutside(on)
        "previewAutoHide" -> {
            flags.setPreviewAutoHide(on)
            flags.previewAutoHide() == on
        }
        else -> false
    }

    fun setTerminal(mode: String): Boolean {
        if (mode == "root" && !PhoneServices.of(activity).shellManager.root.state.value.enabled) return false
        return settings.setTerminal(mode)
    }

    /** A page can request forwarding. Only the phone owner can enable it. */
    fun requestVoiceSetting(key: String, enabled: Boolean, current: () -> Boolean, refresh: () -> Unit) {
        if (key != "vendorWake" && key != "voiceAutoSubmit") return
        val auto = key == "voiceAutoSubmit"
        fun save(on: Boolean) {
            if (auto) flags.setVoiceAutoSubmit(on) else flags.setVendorWake(on)
        }
        fun active() = current() && !activity.isFinishing && !activity.isDestroyed &&
            activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        if (!active() || !activity.hasWindowFocus()) return
        if (!enabled || (if (auto) flags.voiceAutoSubmit() else flags.vendorWake())) {
            if (!enabled) save(false)
            refresh()
            return
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(if (auto) R.string.vendor_auto_title else R.string.vendor_wake)
            .setMessage(if (auto) R.string.vendor_auto_detail else R.string.vendor_wake_detail)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.vendor_wake_enable) { _, _ ->
                if (active()) {
                    save(true)
                    if (!auto && !DeckPermissions.granted(activity, android.Manifest.permission.RECORD_AUDIO)) {
                        deckPermissionRequests.request(DeckPermission.Microphone)
                    }
                }
            }.create()
        val lifetime = object : DefaultLifecycleObserver {
            override fun onPause(owner: LifecycleOwner) = dialog.dismiss()
        }
        dialog.setOnDismissListener {
            activity.lifecycle.removeObserver(lifetime)
            if (active()) refresh()
        }
        activity.lifecycle.addObserver(lifetime)
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured = true
    }

    fun setVolumeKeyDarkScreen(enabled: Boolean): Boolean {
        flags.setVolumeKeyDarkScreen(enabled)
        if (enabled) bridgeOnShell { PhoneServices.of(activity).shellManager.engine.need() }
        return flags.volumeKeyDarkScreen() == enabled
    }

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
        if (key == "basic") {
            if (!settings.setBasicEnabled(on)) return phoneActionResult(false, "save_failed")
            return phoneActionResult(true, if (on) "enabled" else "off")
        }
        val source = when (key) {
            "wireless" -> HelperSource.WirelessDebugging
            "shizuku" -> HelperSource.Shizuku
            "root" -> HelperSource.Root
            else -> return phoneActionResult(false, "unknown")
        }
        val phone = com.meixu6693.dshdeck.cap.phone.PhoneServices.of(activity)
        if (on && source == HelperSource.Shizuku && !phone.shellManager.shizuku.state.value.installed)
            return phoneActionResult(false, "not_installed")
        if (!on && source == HelperSource.Root && settings.terminal.value == "root" && !settings.setTerminal("off"))
            return phoneActionResult(false, "save_failed")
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

    fun snapshot(compatible: Boolean = true): JSONObject {
        val resources = com.meixu6693.dshdeck.i18n.AppLanguage.resources(activity)
        val phoneService = PhoneServices.of(activity)
        val tools = if (compatible) settings.webTools() else emptySet()
        val ready = tools.isNotEmpty()
        val lost = phoneService.needsAccessibility()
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
        return JSONObject()
            .put("version", BuildConfig.VERSION_NAME)
            .put("dailyUsage", true)
            .put("deviceUsage", true)
            .put("permissionGroups", DeckPermissions.groups(activity))
            .put("floatingWindows", flags.floatingWindows())
            .put("floatingVisible", flags.floatingVisible())
            .put("previewVisible", flags.previewVisible())
            .put("previewOutside", flags.previewOutside())
            .put("previewAutoHide", flags.previewAutoHide())
            .put("vendorWake", flags.vendorWake())
            .put("voiceAutoSubmit", flags.voiceAutoSubmit())
            .put("volumeKeyDarkScreen", flags.volumeKeyDarkScreen())
            .put("phone", resources.getString(when {
                lost -> R.string.phone_access_lost
                ready -> R.string.phone_control_available
                else -> R.string.phone_control_setup_required
            }))
            .put("phoneControl", JSONObject().put("ready", ready).put("compatible", compatible)
                .put("tools", org.json.JSONArray(tools)))
            .put("androidTerminal", settings.terminal.value)
            .put("operationScreen", settings.operationScreen)
            .put("phoneSources", org.json.JSONObject()
                .put("basic", JSONObject()
                    .put("enabled", settings.basicEnabled)
                    .put("needsAccessibility", lost)
                    .put("authorized", phoneService.displayAccessible())
                    .put("only", phoneService.basicOnly())
                    .put("singleProfile", BasicScreen.singleProfile(activity)))
                .put("wireless", phoneService.shellManager.sourceEnabled(HelperSource.WirelessDebugging) && phoneService.shellControl.paired)
                .put("shizuku", phoneService.shellManager.sourceEnabled(HelperSource.Shizuku) && phoneService.shellManager.shizuku.state.value.permissionGranted)
                .put("root", phoneService.shellManager.root.state.value.enabled)
                .put("rootPending", phoneService.shellManager.root.state.value.startGrant == com.meixu6693.dshdeck.core.device.shell.RootGrant.Pending))
            .put("rootHint", resources.getString(phoneService.shellManager.root.state.value.startHint))
            .put("shizuku", shizukuText)
            .put("wireless", wirelessText)
            .put("phoneAuth", true)
    }
}
