package com.meixu6693.dshdeck.webshell

import android.util.Log
import android.webkit.JavascriptInterface
import com.meixu6693.dshdeck.core.device.shell.HelperSource
import com.meixu6693.dshdeck.settings.DeckPermission
import com.meixu6693.dshdeck.cap.phone.setup.PairingNotifier
import com.meixu6693.dshdeck.core.device.shell.PairingChannelHealth
import com.meixu6693.dshdeck.setup.ui.SetupPermissionsActivity
import com.meixu6693.dshdeck.settings.DeckPermissionGroup
import com.meixu6693.dshdeck.settings.DeckPermissionRequests
import com.meixu6693.dshdeck.settings.DeckPermissions
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.harness.DeckUpdateCoordinator
import com.meixu6693.dshdeck.harness.HarnessSettings
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.settings.FeatureFlags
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
    private val showGuide: () -> Unit,
    private val showSettings: () -> Unit,
    private val evaluate: (String, android.webkit.ValueCallback<String>?) -> Unit,
) {
    private val deckPermissionRequests get() = permissions()

    @JavascriptInterface
    fun getPhoneTakeover(proof: String?, session: String): String =
        if (!authorized(proof)) "" else activity.phoneWire(session)?.let(WebPhoneTurns::takeoverId).orEmpty()

    @JavascriptInterface
    fun acceptPhoneTakeover(proof: String?, session: String, requestId: String): Boolean =
        authorized(proof) && activity.phoneWire(session)?.let { WebPhoneTurns.grantTakeover(it, requestId) } == true

    @JavascriptInterface
    fun setFloatingPreference(proof: String?, key: String, enabled: Boolean): Boolean {
        if (!authorized(proof)) return false
        val flags = FeatureFlags.get(activity)
        return when (key) {
            "floatingVisible" -> flags.setFloatingVisible(enabled)
            "previewVisible" -> flags.setPreviewVisible(enabled)
            "previewOutside" -> flags.setPreviewOutside(enabled)
            else -> false
        }
    }

    @JavascriptInterface
    fun setPreviewAutoHide(proof: String?, enabled: Boolean) {
        if (!authorized(proof)) return
        com.meixu6693.dshdeck.settings.FeatureFlags.get(activity).setPreviewAutoHide(enabled)
    }

    private fun requestDisplayHelper() = bridgeOnShell {
        com.meixu6693.dshdeck.cap.phone.PhoneServices.of(activity)
            ?.shellManager?.engine?.need()
    }

    @JavascriptInterface
    fun setVolumeKeyDarkScreen(proof: String?, enabled: Boolean): Boolean {
        if (!authorized(proof)) return false
        val flags = FeatureFlags.get(activity)
        flags.setVolumeKeyDarkScreen(enabled)
        if (enabled) requestDisplayHelper()
        return flags.volumeKeyDarkScreen() == enabled
    }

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
        return deckPermissionRequests.openTarget(permission)
    }

    /** 在 Web 内打开 DSH 设置页（账号菜单 → 设置），不做原生兜底。 */
    @JavascriptInterface
    fun openDeckSettings(proof: String?): Boolean {
        if (!authorized(proof)) return false
        bridgeOnShell {
            evaluate(
                "(function(){try{" +
                    "var t=document.querySelector('[aria-label=\"打开侧边栏\"]');if(t)t.click();" +
                    "var tries=0;" +
                    "var open=setInterval(function(){" +
                        "tries++;" +
                        "var m=document.querySelector('[aria-label=\"账号菜单\"]');" +
                        "if(m){m.click();clearInterval(open);" +
                            "var pick=setInterval(function(){" +
                                "var b=[].slice.call(document.querySelectorAll('*')).filter(function(x){" +
                                    "return (x.textContent||'').trim()==='设置'&&x.children.length===0})[0];" +
                                "if(b){(b.closest('[role=menuitem],button,a,[role=button]')||b).click();clearInterval(pick)}},120);" +
                            "setTimeout(function(){clearInterval(pick)},1600)}" +
                        "else if(tries>20){clearInterval(open)}" +
                    "},120);" +
                    "return true}catch(e){return false}})()",
                null,
            )
        }
        return true
    }

    @JavascriptInterface
    fun openPermissionGuide(proof: String?) {
        if (!authorized(proof)) return
        bridgeOnShell { showGuide() }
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

    private fun startWirelessPairing(phone: com.meixu6693.dshdeck.cap.phone.PhoneServices): String {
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
        if (!shizuku.installed) return startWirelessPairing(phone)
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
        return startWirelessPairing(phone)
    }

    @JavascriptInterface
    fun setOperationScreen(proof: String?, value: String): Boolean =
        authorized(proof) && com.meixu6693.dshdeck.harness.PhoneControlSettings.get(activity).setOperationScreen(value)

    @JavascriptInterface
    fun setPhoneSource(proof: String?, key: String, on: Boolean): String {
        if (!authorized(proof)) return phoneActionResult(false, "forbidden")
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
            source == HelperSource.Shizuku -> grantShizuku(proof)
            source == HelperSource.WirelessDebugging && !phone.shellManager.wirelessPaired -> startWirelessPairing(phone)
            else -> phoneActionResult(true, "enabled")
        }
    }

    @JavascriptInterface
    fun setAndroidTerminal(proof: String?, mode: String): Boolean {
        if (!authorized(proof)) return false
        val phone = com.meixu6693.dshdeck.cap.phone.PhoneServices.of(activity)
        if (mode == "root" && !phone.shellManager.root.state.value.enabled) return false
        return com.meixu6693.dshdeck.harness.PhoneControlSettings.get(activity).setTerminal(mode)
    }

    /** Shizuku 授权：已运行未授权时请求授权，未运行时打开 Shizuku；不打开 Deck 页面。 */
    @JavascriptInterface
    fun grantShizuku(proof: String?): String {
        if (!authorized(proof)) return phoneActionResult(false, "forbidden")
        val phone = com.meixu6693.dshdeck.cap.phone.PhoneServices.of(activity)
        val state = phone.shellManager.shizuku.state.value
        if (!state.installed) return phoneActionResult(false, "not_installed")
        if (state.ready) return phoneActionResult(true, "shizuku_ready")
        bridgeOnShell { phone.shellManager.shizuku.openGrantPermissionOrApp(activity) }
        return phoneActionResult(true, if (state.running) "shizuku_permission" else "shizuku_open")
    }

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
        val flags = FeatureFlags.get(activity)
        val resources = com.meixu6693.dshdeck.i18n.AppLanguage.resources(activity)
        val permissionRows = DeckPermissions.read(activity)
        val permissionGroups = org.json.JSONArray(DeckPermissionGroup.entries.map { group ->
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
        val phoneService = com.meixu6693.dshdeck.cap.phone.PhoneServices.of(activity)
        val compatible = WebShellHostKeeper.current()?.cuaCompatible == true
        val phoneReady = compatible &&
            com.meixu6693.dshdeck.cap.phone.a11y.ScreenAccessibility.instance.value != null &&
            phoneService.hub.shell.value?.asBinder()?.isBinderAlive == true
        val phoneText = resources.getString(when {
            phoneReady -> R.string.phone_control_available
            else -> R.string.phone_control_setup_required
        })
        val shizukuText = runCatching {
            val phone = com.meixu6693.dshdeck.cap.phone.PhoneServices.of(activity)
                ?: return@runCatching "不可用"
            val state = phone.shellManager.shizuku.state.value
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
        return org.json.JSONObject()
            .put("host", org.json.JSONObject().put("alive", WebShellHostKeeper.current()?.isAlive() == true))
            .put("permissionGroups", permissionGroups)
            .put("floatingVisible", flags.floatingVisible())
            .put("previewVisible", flags.previewVisible())
            .put("previewOutside", flags.previewOutside())
            .put("previewAutoHide", flags.previewAutoHide())
            .put("volumeKeyDarkScreen", flags.volumeKeyDarkScreen())
            .put("phone", phoneText)
            .put("androidTerminal", com.meixu6693.dshdeck.harness.PhoneControlSettings.get(activity).terminal.value)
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
            .put("phoneControl", org.json.JSONObject().put("ready", phoneReady).put("compatible", compatible))
            .put("version", BuildConfig.VERSION_NAME)
            .put("runtimeChannel", runtimeChannel)
            .put("runtimeVersion", activeRuntime?.version.orEmpty())
            .put("dailyUpdates", HarnessSettings(activity).dailyUpdates)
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
