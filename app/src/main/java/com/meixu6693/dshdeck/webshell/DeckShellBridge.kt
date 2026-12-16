package com.meixu6693.dshdeck.webshell

import android.util.Log
import com.meixu6693.dshdeck.settings.DarkScreenMode
import android.webkit.JavascriptInterface
import com.meixu6693.dshdeck.settings.DeckPermission
import com.meixu6693.dshdeck.settings.DeckPermissionGroup
import com.meixu6693.dshdeck.settings.DeckPermissionRequests
import com.meixu6693.dshdeck.settings.DeckPermissions
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.settings.FeatureFlags
import com.meixu6693.dshdeck.share.ShareIntake
import kotlinx.coroutines.launch

/** Activity state is read on demand so navigation immediately revokes page access. */
internal class DeckShellBridge(
    private val activity: WebShellActivity,
    private val loopback: () -> Boolean,
    private val permissions: () -> DeckPermissionRequests,
    private val bridgeOnShell: (() -> Unit) -> Unit,
    private val capture: (Boolean) -> Unit,
    private val showGuide: () -> Unit,
    private val showSettings: () -> Unit,
    private val evaluate: (String, android.webkit.ValueCallback<String>?) -> Unit,
) {
    private val onLoopbackPage get() = loopback()
    private val deckPermissionRequests get() = permissions()


    /** 待授权的手机操作由会话卡片呈现：客户端轮询这个状态。 */
    @JavascriptInterface
    fun getPhoneApproval(): String {
        if (!onLoopbackPage) return ""
        val ask = com.meixu6693.dshdeck.harness.PhoneApprovalPrompt.current.value ?: return ""
        return org.json.JSONObject().apply {
            put("title", ask.title)
            put("detail", ask.detail)
            put("rememberable", ask.rememberable)
            put("session", ask.session)
        }.toString()
    }

    /** 副屏租约：谁的会话正占着手机、谁在等。客户端按 props.sessionId 过滤后渲染等待卡片。 */
    @JavascriptInterface
    fun getPhoneLease(): String =
        if (!onLoopbackPage) "{}" else
        com.meixu6693.dshdeck.takeover.PhoneControlCommands.snapshotJson()

    /** Web 卡片「强行接管」：把手机从别的会话手里抢过来。 */
    @JavascriptInterface
    fun requestPhoneTakeover(session: String): Boolean =
        if (!onLoopbackPage) false else
        com.meixu6693.dshdeck.takeover.PhoneControlCommands.preempt(session)

    /** Web 卡片「我来操作」：按会话 + 调用 ID 打开该次接管的预览。 */
    /** 会话卡片点了「允许一次 / 本次会话都允许」：写授权，agent 重试那次调用就能过。 */
    @JavascriptInterface
    fun approvePhoneRequest(requestKey: Int, remember: Boolean): Boolean {
        if (!onLoopbackPage) return false
        // 阻塞式授权：工具调用正等着这个答复，回填后同一次调用继续执行。
        val waiting = com.meixu6693.dshdeck.harness.PhoneApprovalPrompt.current.value
        if (waiting != null) {
            com.meixu6693.dshdeck.harness.PhoneApprovalPrompt.answer(
                if (remember) com.meixu6693.dshdeck.harness.PhoneApprovalPrompt.Decision.Session
                else com.meixu6693.dshdeck.harness.PhoneApprovalPrompt.Decision.Once,
            )
            return true
        }
        val settings = com.meixu6693.dshdeck.harness.PhoneControlSettings.get(activity)
        val approved = settings.approvals.approve(requestKey, settings.grants, remember) != null
        if (approved) settings.saveGrants()
        // 卡片晚到或用户重复点击时，队列里已经没有这一项：刚答复过就按成功处理，别弹错误。
        return approved || settings.approvals.wasAnswered(requestKey)
    }

    /** 会话卡片点了「拒绝」：这一轮不再重复问同一个应用。 */
    @JavascriptInterface
    fun declinePhoneRequest(requestKey: Int): Boolean {
        if (!onLoopbackPage) return false
        if (com.meixu6693.dshdeck.harness.PhoneApprovalPrompt.current.value != null) {
            com.meixu6693.dshdeck.harness.PhoneApprovalPrompt.answer(
                com.meixu6693.dshdeck.harness.PhoneApprovalPrompt.Decision.Deny,
            )
            return true
        }
        val settings = com.meixu6693.dshdeck.harness.PhoneControlSettings.get(activity)
        return settings.approvals.decline(requestKey, settings.grants) != null
    }

    /** 点击策略：内置风险清单 + 用户覆盖 + 最近一次点击路径/风控命中。 */
    @JavascriptInterface
    fun getClickPolicy(): String {
        if (!onLoopbackPage) return "{}"
        val risk = com.meixu6693.dshdeck.core.cap.phone.ClickPolicy
        val root = org.json.JSONObject()
        root.put("ok", true)
        root.put("lastVia", risk.lastVia ?: org.json.JSONObject.NULL)
        root.put("risk", risk.lastRisk ?: org.json.JSONObject.NULL)
        root.put("riskApps", org.json.JSONArray())
        root.put("injection", risk.injection.name.lowercase())
        val overrides = org.json.JSONObject()
        com.meixu6693.dshdeck.settings.ClickPolicyStore.all().forEach { (pkg, strategy) -> overrides.put(pkg, strategy) }
        root.put("overrides", overrides)
        return root.toString()
    }

    /** 设置某个应用的点击策略：semantic / pacedTouch / handoff。 */
    @JavascriptInterface
    fun setClickStrategy(packageName: String, strategy: String): Boolean {
        if (!onLoopbackPage) return false
        val value = com.meixu6693.dshdeck.core.cap.phone.ClickPolicy.Strategy.entries
            .firstOrNull { it.name.equals(strategy, ignoreCase = true) } ?: return false
        com.meixu6693.dshdeck.settings.ClickPolicyStore.setStrategy(packageName, value)
        return true
    }

    /** 注入通道切换：auto / helper / gesture / pacedStroke（测试用，随时可切）。 */
    @JavascriptInterface
    fun setClickInjection(mode: String): Boolean {
        if (!onLoopbackPage) return false
        val target = com.meixu6693.dshdeck.core.cap.phone.ClickPolicy.Injection.entries
            .firstOrNull { it.name.equals(mode, true) } ?: return false
        com.meixu6693.dshdeck.settings.ClickPolicyStore.setInjection(target)
        return com.meixu6693.dshdeck.core.cap.phone.ClickPolicy.injection == target
    }

    @JavascriptInterface
    fun openPhoneHandoff(session: String, callId: String): Boolean =
        if (!onLoopbackPage) false else
        com.meixu6693.dshdeck.takeover.PhoneControlCommands.openHandoff(activity, session, callId)

    @JavascriptInterface
    fun setFloatingPreference(key: String, enabled: Boolean): Boolean {
        if (!onLoopbackPage) return false
        val flags = FeatureFlags.get(activity)
        return when (key) {
            "floatingVisible" -> flags.setFloatingVisible(enabled)
            "previewVisible" -> flags.setPreviewVisible(enabled)
            "previewOutside" -> flags.setPreviewOutside(enabled)
            else -> false
        }
    }

    @JavascriptInterface
    fun setPreviewAutoHide(enabled: Boolean) {
        if (!onLoopbackPage) return
        com.meixu6693.dshdeck.settings.FeatureFlags.get(activity).setPreviewAutoHide(enabled)
    }

    @JavascriptInterface
    fun setDarkScreenMode(value: String): Boolean {
        if (!onLoopbackPage) return false
        val mode = DarkScreenMode.entries.firstOrNull { it.name == value } ?: return false
        val flags = FeatureFlags.get(activity)
        if (!flags.setDarkScreenMode(mode)) return false
        if (flags.volumeKeyDarkScreen() && mode == DarkScreenMode.ScreenOff) requestDisplayHelper()
        return true
    }

    private fun requestDisplayHelper() = bridgeOnShell {
        com.meixu6693.dshdeck.cap.phone.PhoneServices.of(activity)
            ?.shellManager?.engine?.need()
    }

    @JavascriptInterface
    fun setVolumeKeyDarkScreen(enabled: Boolean): Boolean {
        if (!onLoopbackPage) return false
        val flags = FeatureFlags.get(activity)
        flags.setVolumeKeyDarkScreen(enabled)
        if (enabled && flags.darkScreenMode() == DarkScreenMode.ScreenOff) requestDisplayHelper()
        return flags.volumeKeyDarkScreen() == enabled
    }

    @JavascriptInterface
    fun testPhonePreview(needsYou: Boolean) {
        if (!onLoopbackPage) return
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
    fun requestOverlayPermission() {
        if (!onLoopbackPage) return
        requestPermission(DeckPermission.Overlay.key)
    }

    @JavascriptInterface
    fun captureHorizontal(captured: Boolean) {
        if (!onLoopbackPage) return
        // The DSH page reports a control that owns the swipe (scrubber, slider,
        // horizontal scroller). Never let a non-loopback page disable gestures.
        capture(captured)
    }

    @JavascriptInterface
    fun openSystemSettings() {
        if (!onLoopbackPage) return
        // 必须显式指到外层:不写 activity 会解析成这个桥方法自身,
        // 点一次「Deck 系统设置」就无限递归 → StackOverflowError 把进程干掉。
        bridgeOnShell { showSettings() }
    }

    /**
     * 手机权限状态：Web 设置页的行直接用它渲染，不再进入 App 的权限页。
     */
    @JavascriptInterface
    fun phoneStatus(): String {
        if (!onLoopbackPage) return "{\"rows\":[]}"
        val rows = com.meixu6693.dshdeck.settings.DeckPermissions.read(activity)
        return buildString {
            append("{\"rows\":[")
            rows.forEachIndexed { index, row ->
                if (index > 0) append(',')
                append("{\"key\":\"").append(row.permission.key)
                    .append("\",\"title\":\"").append(quote(activity.getString(row.permission.title)))
                    .append("\",\"status\":\"").append(quote(activity.getString(row.status)))
                    .append("\",\"on\":").append(row.enabled).append('}')
            }
            append("]}")
        }
    }

    /** 手机控制授权快照：总开关、能力组开关、按应用分组的允许/拒绝。 */
    @JavascriptInterface
    fun phoneGrants(): String {
        if (!onLoopbackPage) return "{}"
        return com.meixu6693.dshdeck.settings.PhoneGrantBridge.snapshot(
            activity,
            com.meixu6693.dshdeck.harness.PhoneControlSettings.get(activity),
        )
    }

    /** 能力组三态：allow / ask / deny。 */
    @JavascriptInterface
    fun setPhoneGroupMode(group: String, mode: String): Boolean {
        if (!onLoopbackPage) return false
        return com.meixu6693.dshdeck.settings.PhoneGrantBridge.setGroupMode(
            com.meixu6693.dshdeck.harness.PhoneControlSettings.get(activity),
            group,
            mode,
        )
    }

    /** 一次撤销所有应用授权（能力组开关与总开关保留）。 */
    @JavascriptInterface
    fun revokeAllPhoneGrants(): Boolean {
        if (!onLoopbackPage) return false
        val settings = com.meixu6693.dshdeck.harness.PhoneControlSettings.get(activity)
        settings.grants.revokeAll()
        settings.saveGrants()
        return true
    }

    /** 应用授权列表：全部已安装应用，改过授权的置顶；没有读取权限时返回 needsPermission。 */
    @JavascriptInterface
    fun phoneApps(query: String, offset: Int, limit: Int): String {
        if (!onLoopbackPage) return "{\"needsPermission\":false,\"total\":0,\"apps\":[]}"
        return com.meixu6693.dshdeck.settings.PhoneGrantBridge.apps(
            activity,
            com.meixu6693.dshdeck.harness.PhoneControlSettings.get(activity),
            query,
            offset,
            limit,
        )
    }

    @JavascriptInterface
    fun setPhoneGrant(packageName: String, user: Int, group: String, decision: String): Boolean {
        if (!onLoopbackPage) return false
        return com.meixu6693.dshdeck.settings.PhoneGrantBridge.setGrant(
            com.meixu6693.dshdeck.harness.PhoneControlSettings.get(activity),
            packageName, user, group, decision,
        )
    }

    @JavascriptInterface
    fun revokePhoneGrants(packageName: String, user: Int): Boolean {
        if (!onLoopbackPage) return false
        return com.meixu6693.dshdeck.settings.PhoneGrantBridge.revoke(
            com.meixu6693.dshdeck.harness.PhoneControlSettings.get(activity),
            packageName, user,
        )
    }

    @JavascriptInterface
    fun setPhoneGroupEnabled(group: String, enabled: Boolean): Boolean {
        if (!onLoopbackPage) return false
        return com.meixu6693.dshdeck.settings.PhoneGrantBridge.setGroupEnabled(
            com.meixu6693.dshdeck.harness.PhoneControlSettings.get(activity),
            group, enabled,
        )
    }

    @JavascriptInterface
    fun setPhoneControlEnabled(enabled: Boolean): Boolean {
        if (!onLoopbackPage) return false
        com.meixu6693.dshdeck.harness.PhoneControlSettings.get(activity).setEnabled(enabled)
        return true
    }

    /** 设置页的「去开启」：只跳系统页（运行时权限走系统弹窗），不打开任何 App 页面。 */
    @JavascriptInterface
    fun openPermissionTarget(kind: String): Boolean {
        if (!onLoopbackPage) return false
        val permission = com.meixu6693.dshdeck.settings.DeckPermission.fromKey(kind) ?: return false
        return deckPermissionRequests.openTarget(permission)
    }

    /** 在 Web 内打开 DSH 设置页（账号菜单 → 设置），不做原生兜底。 */
    @JavascriptInterface
    fun openDeckSettings(): Boolean {
        if (!onLoopbackPage) return false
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
    fun openPermissionGuide() {
        if (!onLoopbackPage) return
        bridgeOnShell { showGuide() }
    }

    /** 刷新 Shizuku 状态(插件设置里点一下就重查);不主动连接、不改设置。 */
    @JavascriptInterface
    fun refreshPhoneStatus() {
        if (!onLoopbackPage) return
        Log.i("DeckShellBridge", "refreshPhoneStatus")
        val phone = com.meixu6693.dshdeck.cap.phone.PhoneServices.of(activity) ?: return
        runCatching { phone.shellManager.refreshShizukuAsync() }
    }

    private fun phoneActionResult(ok: Boolean, action: String): String =
        org.json.JSONObject().put("ok", ok).put("action", action).toString()

    private fun startWirelessPairing(phone: com.meixu6693.dshdeck.cap.phone.PhoneServices): String {
        bridgeOnShell {
            phone.pairing.begin()
            deckPermissionRequests.openSettings(
                com.meixu6693.dshdeck.cap.phone.setup.DeveloperSettings.wirelessDebuggingPage(),
            )
        }
        return phoneActionResult(true, "pairing")
    }

    /** 手机助手连接/授权：按当前状态发起下一步连接或系统授权，不打开 App 设置页。 */
    @JavascriptInterface
    fun connectPhone(): String {
        if (!onLoopbackPage) return phoneActionResult(false, "forbidden")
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
    fun connectWireless(): String {
        if (!onLoopbackPage) return phoneActionResult(false, "forbidden")
        val phone = com.meixu6693.dshdeck.cap.phone.PhoneServices.of(activity)
        val helper = phone.hub.shell.value
        if (helper != null && helper.asBinder().isBinderAlive) return phoneActionResult(true, "connected")
        if (phone.shellControl.paired) {
            phone.pairing.scope.launch { runCatching { phone.shellControl.retry() } }
            return phoneActionResult(true, "connecting")
        }
        return startWirelessPairing(phone)
    }

    /** Shizuku 授权：已运行未授权时请求授权，未运行时打开 Shizuku；不打开 Deck 页面。 */
    @JavascriptInterface
    fun grantShizuku(): String {
        if (!onLoopbackPage) return phoneActionResult(false, "forbidden")
        val phone = com.meixu6693.dshdeck.cap.phone.PhoneServices.of(activity)
        val state = phone.shellManager.shizuku.state.value
        if (!state.installed) return phoneActionResult(false, "not_installed")
        if (state.ready) return phoneActionResult(true, "shizuku_ready")
        bridgeOnShell { phone.shellManager.shizuku.openGrantPermissionOrApp(activity) }
        return phoneActionResult(true, if (state.running) "shizuku_permission" else "shizuku_open")
    }

    /** 分享导入:页面取待处理批次(JSON),没有待处理返回 null。 */
    @JavascriptInterface
    fun pendingShare(): String? = if (onLoopbackPage) ShareIntake.pendingJson() else null

    /** 分块读暂存文件,返回 base64;单次最多 256 KiB。 */
    @JavascriptInterface
    fun readShareFile(token: String, index: Int, offset: Long, length: Int): String? =
        if (onLoopbackPage) ShareIntake.readChunk(token, index, offset, length) else null

    /** 页面处理完(或放弃)后清掉暂存。 */
    @JavascriptInterface
    fun finishShare(token: String, done: Boolean) {
        if (onLoopbackPage) ShareIntake.finish(token, done)
    }

    @JavascriptInterface
    fun getAppSettings(): String {
        if (!onLoopbackPage) return "{}"
        val version = runCatching { BuildConfig.VERSION_NAME }.getOrDefault("—")
        val activeRuntime = runCatching {
            com.meixu6693.dshdeck.harness.HarnessRuntime(activity).activeIdentity
        }.getOrNull()
        val runtimeChannel = activeRuntime?.channel?.tag.orEmpty()
        val update = com.meixu6693.dshdeck.harness.HarnessChannelInstaller.snapshot()
        val flags = FeatureFlags.get(activity)
        val resources = com.meixu6693.dshdeck.i18n.AppLanguage.resources(activity)
        val permissionRows = DeckPermissions.read(activity)
        // The published Bridge package still reads the flat permission flags.
        val permissions = org.json.JSONObject()
        for (row in permissionRows) {
            permissions.put(row.permission.key, row.enabled)
        }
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
        val phoneEnabled = com.meixu6693.dshdeck.harness.PhoneControlSettings.get(activity).enabled.value
        val phoneReady = phoneEnabled &&
            com.meixu6693.dshdeck.cap.phone.a11y.ScreenAccessibility.instance.value != null &&
            phoneService.hub.shell.value?.asBinder()?.isBinderAlive == true
        val phoneText = resources.getString(when {
            !phoneEnabled -> R.string.phone_control_disabled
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
            val paired = phoneService.shellControl.paired
            val enabled = com.meixu6693.dshdeck.cap.phone.setup.DeveloperSettings
                .wirelessDebugging(activity.contentResolver)
            resources.getString(when {
                paired -> R.string.phone_wireless_paired
                enabled -> R.string.phone_wireless_unpaired
                else -> R.string.phone_wireless_off
            })
        }.getOrDefault("不可用")
        return "{" +
            "\"host\":{\"alive\":" + (WebShellHostKeeper.current()?.isAlive() == true) + "}," +
            "\"permissions\":" + permissions + "," +
            "\"permissionGroups\":" + permissionGroups + "," +
            "\"autoArchive\":{\"enabled\":true,\"maxSessions\":20,\"maxDays\":7}," +
            "\"floatingVisible\":" + flags.floatingVisible() + "," +
            "\"previewVisible\":" + flags.previewVisible() + "," +
            "\"previewOutside\":" + flags.previewOutside() + "," +
            "\"pip\":true,\"teach\":true,\"previewAutoHide\":" + flags.previewAutoHide() + "," +
            "\"volumeKeyDarkScreen\":" + flags.volumeKeyDarkScreen() + "," +
            "\"phone\":" + quote(phoneText) + ",\"shizuku\":" + quote(shizukuText) +
            ",\"wireless\":" + quote(wirelessText) + ",\"phoneAuth\":true,\"version\":" + quote(version) + "," +
            "\"phoneControl\":{\"enabled\":" + phoneEnabled + ",\"ready\":" + phoneReady + "}," +
            "\"updateChannel\":" + quote(runtimeChannel.ifEmpty { "latest" }) + "," +
            "\"runtimeChannel\":" + quote(runtimeChannel) + "," +
            "\"runtimeVersion\":" + quote(activeRuntime?.version.orEmpty()) + "," +
            "\"update\":{" +
            "\"phase\":\"" + update.phase.name.lowercase() + "\"," +
            "\"channel\":\"" + update.channel + "\"," +
            "\"received\":" + update.received + "," +
            "\"total\":" + update.total + "," +
            "\"version\":" + quote(update.version) + "," +
            "\"message\":" + quote(update.message) + "}," +
            "\"deckUpdates\":" + com.meixu6693.dshdeck.harness.DeckUpdateCoordinator.snapshot() + "}"
    }

    @JavascriptInterface
    fun requestPermission(name: String): String {
        if (!onLoopbackPage) return "{\"ok\":false}"
        val permission = DeckPermission.fromKey(name)
        if (permission == null || !permission.supported(activity)) return "{\"ok\":false}"
        bridgeOnShell { deckPermissionRequests.request(permission) }
        return "{\"ok\":true}"
    }

    /** 插件里切换运行时通道:记住选择并在后台下载替换,页面继续可用。 */
    @JavascriptInterface
    fun setUpdateChannel(tag: String): String {
        if (!onLoopbackPage) return "{\"ok\":false}"
        val channel = com.meixu6693.dshdeck.harness.HarnessChannel.fromTag(tag)
            ?: return "{\"ok\":false,\"message\":\"未知通道\"}"
        val started = com.meixu6693.dshdeck.harness.HarnessChannelInstaller
            .start(activity.applicationContext, channel)
        return if (started) "{\"ok\":true,\"message\":\"已开始下载\"}"
        else "{\"ok\":false,\"message\":\"已有任务在进行\"}"
    }

    @JavascriptInterface
    fun checkDeckUpdates(tag: String): Boolean {
        if (!onLoopbackPage) return false
        val channel = com.meixu6693.dshdeck.harness.HarnessChannel.fromTag(tag) ?: return false
        return com.meixu6693.dshdeck.harness.DeckUpdateCoordinator.check(activity.application as DeckApp, channel)
    }

    @JavascriptInterface
    fun downloadDeckUpdate(item: String): Boolean {
        if (!onLoopbackPage) return false
        return com.meixu6693.dshdeck.harness.DeckUpdateCoordinator.start(activity.application as DeckApp, item)
    }

    /** 桥上的 JSON 只拼自己写的字段,顺手做一次转义,免得异常文本把整个 JSON 弄坏。 */
    private fun quote(value: String): String {
        val out = StringBuilder(value.length + 2)
        out.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (ch < ' ') out.append("\\u").append(ch.code.toString(16).padStart(4, '0')) else out.append(ch)
            }
        }
        out.append('"')
        return out.toString()
    }
}
