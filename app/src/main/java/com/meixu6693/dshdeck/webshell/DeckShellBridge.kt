package com.meixu6693.dshdeck.webshell

import android.util.Log
import android.webkit.JavascriptInterface
import com.meixu6693.dshdeck.core.device.shell.HelperSource
import com.meixu6693.dshdeck.settings.DeckPermission
import com.meixu6693.dshdeck.settings.DeckPermissionRequests
import com.meixu6693.dshdeck.settings.FeatureFlags
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.harness.DeckUpdateCoordinator
import com.meixu6693.dshdeck.harness.HarnessSettings
import com.meixu6693.dshdeck.share.ShareIntake
import com.meixu6693.dshdeck.task.WebPhoneTurns
import kotlinx.coroutines.launch

/** Activity state is read on demand so navigation immediately revokes page access. */
internal class DeckShellBridge(
    private val activity: WebShellActivity,
    private val authorized: (String?) -> Boolean,
    private val permissions: () -> DeckPermissionRequests,
    private val bridgeOnShell: (() -> Unit) -> Unit,
    private val capture: (Boolean) -> Unit,
    private val showSettings: () -> Unit,
    private val evaluate: (String, android.webkit.ValueCallback<String>?) -> Unit,
) {
    private val deckPermissionRequests get() = permissions()

    @JavascriptInterface
    fun takeResumeSession(proof: String?): String =
        if (authorized(proof)) activity.takeResumeSession() else ""

    @JavascriptInterface
    fun getPhoneTakeover(proof: String?, session: String): String =
        if (!authorized(proof)) "" else activity.phoneWire(session)?.let(WebPhoneTurns::takeoverId).orEmpty()

    @JavascriptInterface
    fun acceptPhoneTakeover(proof: String?, session: String, requestId: String): Boolean =
        authorized(proof) && activity.phoneWire(session)?.let { WebPhoneTurns.grantTakeover(it, requestId) } == true

    @JavascriptInterface
    fun setFloatingPreference(proof: String?, key: String, enabled: Boolean): Boolean =
        authorized(proof) && connections.setFloatingPreference(key, enabled)

    @JavascriptInterface
    fun setPreviewAutoHide(proof: String?, enabled: Boolean) {
        if (!authorized(proof)) return
        connections.setFloatingPreference("previewAutoHide", enabled)
    }

    @JavascriptInterface
    fun requestVoiceSetting(proof: String?, key: String, enabled: Boolean): Boolean {
        if (!authorized(proof) || key !in setOf("vendorWake", "lockedWake", "voiceAutoSubmit", "wakeReply")) return false
        bridgeOnShell {
            if (authorized(proof)) activity.requestVoiceSetting(connections, key, enabled)
        }
        return true
    }

    @JavascriptInterface
    fun setWakeReplyVoice(proof: String?, voice: String): Boolean =
        authorized(proof) && FeatureFlags.get(activity).setWakeReplyVoice(voice)

    @JavascriptInterface
    fun previewWakeReply(proof: String?): Boolean {
        if (!authorized(proof)) return false
        bridgeOnShell {
            if (authorized(proof)) WakeReplies.preview(activity) { authorized(proof) }
        }
        return true
    }

    @JavascriptInterface
    fun setVolumeKeyDarkScreen(proof: String?, enabled: Boolean): Boolean =
        authorized(proof) && connections.setVolumeKeyDarkScreen(enabled)

    @JavascriptInterface
    fun testPhonePreview(proof: String?, needsYou: Boolean) {
        if (!authorized(proof)) return
        if (!BuildConfig.DEBUG) return
        val bmp = android.graphics.Bitmap.createBitmap(360, 640, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        canvas.drawColor(0xFF202020.toInt())
        val paint = android.graphics.Paint().apply { color = 0xFFFFFFFF.toInt(); textSize = 28f }
        canvas.drawText(if (needsYou) "NEEDS YOU" else "RUNNING", 24f, 80f, paint)
        PhonePreviewOverlay.show(activity, bmp, needsYou, false)
    }

    /** Cached Web clients open the same permission guide as Deck settings. */
    @JavascriptInterface
    fun requestOverlayPermission(proof: String?) {
        if (!authorized(proof)) return
        requestPermission(proof, DeckPermission.Overlay.key)
    }

    @JavascriptInterface
    fun captureHorizontal(proof: String?, captured: Boolean) {
        if (!authorized(proof)) return
        // The DSH page reports a control that owns the swipe (scrubber, slider,
        // horizontal scroller). Never let a non-loopback page disable gestures.
        capture(captured)
    }

    @JavascriptInterface
    fun openDeviceDirectories(proof: String?) {
        if (!authorized(proof)) return
        bridgeOnShell {
            activity.startActivity(android.content.Intent(activity, com.meixu6693.dshdeck.files.ui.DeviceDirectoriesActivity::class.java))
        }
    }

    @JavascriptInterface
    fun openSystemSettings(proof: String?) {
        if (!authorized(proof)) return
        // 必须显式指到外层:不写 activity 会解析成这个桥方法自身,
        // 点一次「Deck 系统设置」就无限递归 → StackOverflowError 把进程干掉。
        bridgeOnShell { showSettings() }
    }

    /** 设置页的「去开启」：只跳系统页（运行时权限走系统弹窗），不打开任何 App 页面。 */
    @JavascriptInterface
    fun openPermissionTarget(proof: String?, kind: String): Boolean {
        if (!authorized(proof)) return false
        val permission = com.meixu6693.dshdeck.settings.DeckPermission.fromKey(kind) ?: return false
        if (permission == DeckPermission.PhoneHelper || !permission.supported(activity)) return false
        // JavaScript interfaces run off the UI thread. Recheck this page when
        // the Activity is ready to launch Settings.
        bridgeOnShell {
            if (authorized(proof)) deckPermissionRequests.openTarget(permission)
        }
        return true
    }

    /** DSH owns navigation and the lifetime of the Deck settings section. */
    @JavascriptInterface
    fun openDeckSettings(proof: String?): Boolean {
        if (!authorized(proof)) return false
        bridgeOnShell {
            if (authorized(proof)) evaluate("window.dispatchEvent(new Event('deck-open-settings'))", null)
        }
        return true
    }

    /** 刷新 Shizuku 状态(插件设置里点一下就重查);不主动连接、不改设置。 */
    @JavascriptInterface
    fun refreshPhoneStatus(proof: String?) {
        if (!authorized(proof)) return
        Log.i("DeckShellBridge", "refreshPhoneStatus")
        val phone = com.meixu6693.dshdeck.cap.phone.PhoneServices.of(activity) ?: return
        runCatching { phone.shellManager.refreshShizukuAsync() }
    }

    private fun phoneActionResult(ok: Boolean, action: String): String =
        org.json.JSONObject().put("ok", ok).put("action", action).toString()

    private val connections = PhoneConnectionSettings(activity, permissions, bridgeOnShell)

    /** 手机助手连接/授权：按当前状态发起下一步连接或系统授权，不打开 App 设置页。 */
    @JavascriptInterface
    fun connectPhone(proof: String?): String {
        if (!authorized(proof)) return phoneActionResult(false, "forbidden")
        val phone = com.meixu6693.dshdeck.cap.phone.PhoneServices.of(activity)
        val helper = phone.hub.shell.value
        if (helper != null && helper.asBinder().isBinderAlive) return phoneActionResult(true, "connected")
        val shizuku = phone.shellManager.shizuku.state.value
        if (shizuku.running && !shizuku.permissionGranted) {
            bridgeOnShell { phone.shellManager.shizuku.openGrantPermissionOrApp(activity) }
            return phoneActionResult(true, "shizuku_permission")
        }
        if (shizuku.ready || phone.shellControl.paired) {
            phone.pairing.scope.launch { runCatching { phone.shellControl.retry() } }
            return phoneActionResult(true, "connecting")
        }
        if (!shizuku.installed) return connections.startWirelessPairing(phone)
        bridgeOnShell { phone.shellManager.shizuku.openGrantPermissionOrApp(activity) }
        return phoneActionResult(true, "shizuku_open")
    }

    /** 无线调试连接：已配对直接重连，未配对时开始监听并把系统无线调试页打开。 */
    @JavascriptInterface
    fun connectWireless(proof: String?): String {
        if (!authorized(proof)) return phoneActionResult(false, "forbidden")
        val phone = com.meixu6693.dshdeck.cap.phone.PhoneServices.of(activity)
        phone.shellManager.setSourceEnabled(HelperSource.WirelessDebugging, true)
        if (phone.shellControl.paired && phone.hub.currentSource() == HelperSource.WirelessDebugging &&
            phone.hub.shell.value?.asBinder()?.isBinderAlive == true) return phoneActionResult(true, "connected")
        if (phone.shellControl.paired) {
            phone.pairing.scope.launch { runCatching { phone.shellControl.retry() } }
            return phoneActionResult(true, "connecting")
        }
        return connections.startWirelessPairing(phone)
    }

    @JavascriptInterface
    fun setOperationScreen(proof: String?, value: String): Boolean =
        authorized(proof) && com.meixu6693.dshdeck.harness.PhoneControlSettings.get(activity).setOperationScreen(value)

    @JavascriptInterface
    fun setPhoneSource(proof: String?, key: String, on: Boolean): String {
        if (!authorized(proof)) return phoneActionResult(false, "forbidden")
        return connections.setPhoneSource(key, on)
    }

    @JavascriptInterface
    fun setAndroidTerminal(proof: String?, mode: String): Boolean =
        authorized(proof) && connections.setTerminal(mode)

    /** Shizuku 授权：已运行未授权时请求授权，未运行时打开 Shizuku；不打开 Deck 页面。 */
    @JavascriptInterface
    fun grantShizuku(proof: String?): String =
        if (authorized(proof)) connections.grantShizuku() else phoneActionResult(false, "forbidden")

    /** 分享导入:页面取待处理批次(JSON),没有待处理返回 null。 */
    @JavascriptInterface
    fun pendingShare(proof: String?): String? = if (authorized(proof)) ShareIntake.pendingJson() else null

    /** 分块读暂存文件,返回 base64;单次最多 256 KiB。 */
    @JavascriptInterface
    fun readShareFile(proof: String?, token: String, index: Int, offset: Long, length: Int): String? =
        if (authorized(proof)) ShareIntake.readChunk(token, index, offset, length) else null

    /** 页面处理完(或放弃)后清掉暂存。 */
    @JavascriptInterface
    fun finishShare(proof: String?, token: String, done: Boolean) {
        if (authorized(proof)) ShareIntake.finish(token, done)
    }

    @JavascriptInterface
    fun getAppSettings(proof: String?): String {
        if (!authorized(proof)) return "{}"
        val activeRuntime = runCatching {
            com.meixu6693.dshdeck.harness.HarnessRuntime(activity).activeIdentity
        }.getOrNull()
        val runtimeChannel = activeRuntime?.channel?.tag.orEmpty()
        val host = WebShellHostKeeper.current()
        val settings = HarnessSettings(activity)
        val flags = FeatureFlags.get(activity)
        return connections.snapshot(compatible = host?.cuaCompatible == true)
            .put("host", org.json.JSONObject().put("alive", host?.isAlive() == true))
            .put("runtimeChannel", runtimeChannel)
            .put("runtimeVersion", activeRuntime?.version.orEmpty())
            .put("wakeReply", flags.wakeReply())
            .put("wakeReplyVoice", flags.wakeReplyVoice())
            .put("voiceConfirmation", org.json.JSONObject()
                .put("wakeReplyTitle", activity.getString(R.string.wake_reply_title))
                .put("wakeReply", activity.getString(R.string.wake_reply_detail))
                .put("lockedWakeTitle", activity.getString(R.string.locked_wake))
                .put("lockedWake", activity.getString(R.string.locked_wake_detail))
                .put("vendorWakeTitle", activity.getString(R.string.vendor_wake))
                .put("voiceAutoSubmitTitle", activity.getString(R.string.vendor_auto_title))
                .put("vendorWake", activity.getString(R.string.vendor_wake_detail))
                .put("voiceAutoSubmit", activity.getString(R.string.vendor_auto_detail))
                .put("enable", activity.getString(R.string.vendor_wake_enable))
                .put("cancel", activity.getString(android.R.string.cancel)))
            .put("dailyUpdates", settings.dailyUpdates)
            .put("dailyUpdateCheck", DeckUpdateCoordinator.dailySnapshot(settings))
            .put("deckUpdates", DeckUpdateCoordinator.snapshot())
            .toString()
    }

    @JavascriptInterface
    fun requestPermission(proof: String?, name: String): String {
        if (!authorized(proof)) return "{\"ok\":false}"
        val permission = DeckPermission.fromKey(name)
        if (permission == null || !permission.supported(activity)) return "{\"ok\":false}"
        bridgeOnShell { deckPermissionRequests.request(permission) }
        return "{\"ok\":true}"
    }

    @JavascriptInterface
    fun dailyDeckUpdates(proof: String?): String? =
        if (authorized(proof)) DeckUpdateCoordinator.dailyUpdates(activity) else null

    @JavascriptInterface
    fun dismissDailyDeckUpdates(proof: String?, action: String): Boolean =
        authorized(proof) && DeckUpdateCoordinator.dismissDailyUpdates(activity, action)

    @JavascriptInterface
    fun setDailyDeckUpdates(proof: String?, enabled: Boolean): Boolean {
        if (!authorized(proof)) return false
        DeckUpdateCoordinator.setDailyUpdates(activity.application as DeckApp, enabled)
        return true
    }

    @JavascriptInterface
    fun checkDeckUpdates(proof: String?, tag: String): Boolean {
        if (!authorized(proof)) return false
        val channel = com.meixu6693.dshdeck.harness.HarnessChannel.fromTag(tag) ?: return false
        return com.meixu6693.dshdeck.harness.DeckUpdateCoordinator.check(activity.application as DeckApp, channel)
    }

    @JavascriptInterface
    fun downloadDeckUpdate(proof: String?, item: String): Boolean {
        if (!authorized(proof)) return false
        return com.meixu6693.dshdeck.harness.DeckUpdateCoordinator.start(activity.application as DeckApp, item)
    }

    @JavascriptInterface
    fun takeDeckPluginJob(proof: String?): String? {
        if (!authorized(proof)) return null
        return com.meixu6693.dshdeck.harness.DeckUpdateCoordinator.takePluginJob()
    }

    @JavascriptInterface
    fun finishDeckPluginJob(proof: String?, id: String, result: String): Boolean {
        if (!authorized(proof)) return false
        return com.meixu6693.dshdeck.harness.DeckUpdateCoordinator.finishPluginJob(id, result)
    }
}
