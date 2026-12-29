package com.meixu6693.dshdeck.webshell

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.view.Gravity
import com.meixu6693.dshdeck.capsule.WebApprovals
import android.view.View
import android.view.ViewGroup.LayoutParams
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.settings.DeckPermission
import com.meixu6693.dshdeck.settings.DeckPermissionGroup
import com.meixu6693.dshdeck.settings.DeckPermissionRequests
import com.meixu6693.dshdeck.settings.DeckPermissions
import com.meixu6693.dshdeck.settings.NotificationPermission
import com.meixu6693.dshdeck.DeckApp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.testTag
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.cap.web.cdp.WebDevtools
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.harness.PhoneRecoveryPrompt
import com.meixu6693.dshdeck.task.WebPhoneTurns
import com.meixu6693.dshdeck.ui.theme.DeckMotion
import com.meixu6693.dshdeck.ui.theme.DeckShapes
import com.meixu6693.dshdeck.ui.theme.DeckSpace
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import android.content.res.Configuration
import android.webkit.ConsoleMessage
import androidx.core.content.FileProvider
import java.io.File
import com.meixu6693.dshdeck.settings.FeatureFlags
import com.meixu6693.dshdeck.share.ShareIntake
import com.meixu6693.dshdeck.settings.ThemeMode
import com.meixu6693.dshdeck.ui.theme.DeckType
import com.meixu6693.dshdeck.ui.theme.animationsOff
import com.meixu6693.dshdeck.ui.theme.appearanceDark
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * WebShell 的主界面:整屏 WebView 承载本机 DSH 页面。
 *
 * - 只接受 http://127.0.0.1:<port> 的 endpoint;页面里的原生桥只有 [DeckShellBridge] 的白名单方法,
 *   没有通用原生调用;桥只在回环页面里生效。
 * - 任意横向滑动 → window.DeckShellNav.swipe(方向);tab/页面返回/侧栏优先级由页面里注册的导航实现决定。
 *   页面没有注册 DeckShellNav 时手势静默忽略，壳子不关心是哪个插件提供的。
 * - 返回键:先关快捷面板,再交给 DeckShellNav.back(),最后才回后台。
 * - 状态栏 / 底部条透明,页面按系统栏和输入法 inset 让出安全区。
 * - 文件选择是本机最小实现;网页(http(s))在 App 内网页页打开,只有 intent:// 等非网页链接交给系统。
 *
 * 只在 [WebShellHostKeeper] 报告宿主就绪后加载该实例的地址。
 */
class WebShellActivity : ComponentActivity() {

    private lateinit var root: FrameLayout
    private lateinit var gestureHost: EdgeGestureHost
    private lateinit var webView: WebView
    private lateinit var noticeView: ComposeView

    private var endpoint: ShellEndpoint? = null
    private var documentStartScript: String? = null
    private var shellScript: androidx.webkit.ScriptHandler? = null
    private var downloadScript: androidx.webkit.ScriptHandler? = null
    private var blockedNavigations = 0
    private var pageCommitLogged = false

    /** 宿主状态与探活;进程本身由 [WebShellHostKeeper] 持有,这里只是观察者。 */
    private var hostStateJob: Job? = null
    private var healthJob: Job? = null
    private val health = HostHealthTracker()

    /** 当前顶部提示是不是探活给的；宿主恢复后只自动清掉这一条。 */
    private var probeNotice: ShellNotice? = null

    /** 启动页状态：宿主没就绪之前整页盖住 WebView，页面画出第一帧才撤。 */
    private val splashState = mutableStateOf<SplashState>(SplashState.Starting)

    /** 盖在 WebView 上的启动页；撤掉后置空。 */
    private var splashView: ComposeView? = null

    private val splashGate = SplashGate()

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var fullscreenVideo = false
    private var imeVisible = false
    private var rendererGone = false
    private var shareListener: (() -> Unit)? = null

    /** Set by the DSH page on pointerdown when the page owns the horizontal gesture. */
    @Volatile private var pageCapturesHorizontal = false

    /** The native bridge is only trusted after a loopback page has committed. */
    private val pageAccess = ShellPageAccess()
    private val devicePanel = DeckDevicePanel(this, remote = false)
    private val composer = MutableStateFlow<String?>(null)
    internal val activeComposer get() = composer.value
    internal fun phoneWire(session: String? = activeComposer): String? {
        if (!onLoopbackPage || session == null || session != activeComposer) return null
        val host = WebShellHostKeeper.current() ?: return null
        if (ShellEndpoint.parse(host.endpoint)?.origin != endpoint?.origin) return null
        return host.webPhoneHostId?.let { "$it.$session" }
    }
    private val onLoopbackPage get() = pageAccess.allowed

    private data class Picker(val ticket: Any, val result: ValueCallback<Array<Uri>>)
    private data class Media(val ticket: Any, val request: PermissionRequest, val plan: WebShellMediaPermission.Plan)
    private data class Export(val ticket: Any, val id: Int, val reply: androidx.webkit.JavaScriptReplyProxy)
    private var fileChooserCallback: Picker? = null
    private var pendingMediaPermission: Media? = null
    private var mediaDialogOpen = false
    private var settingsExportReply: Export? = null

    private val uploadStaging by lazy { WebUploadStaging(File(cacheDir, "webupload")) }

    private val wakeVoice = mutableStateOf<WakeVoice?>(null)
    private val vendorWakeSettings = mutableStateOf(false)
    private val noticeState = mutableStateOf<ShellNotice?>(null)

    private val deckApkPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        com.meixu6693.dshdeck.harness.DeckUpdateCoordinator.permissionReturned(application as DeckApp)
    }

    private val deckApkInstaller = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        com.meixu6693.dshdeck.harness.DeckUpdateCoordinator.installerReturned()
    }

    internal fun requestDeckApkPermission() {
        deckApkPermission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
    }

    internal fun openDeckApkInstaller(intent: Intent) {
        deckApkInstaller.launch(intent)
    }

    private val settingsExport = registerForActivityResult(ActivityResultContracts.CreateDocument("application/yaml")) { uri ->
        val result = settingsExportReply ?: return@registerForActivityResult
        settingsExportReply = null
        if (!pageAccess.accepts(result.ticket)) return@registerForActivityResult
        if (uri == null) {
            result.reply.postMessage(settingsReply(result.id, ok = false, cancelled = true))
            return@registerForActivityResult
        }
        lifecycleScope.launch {
            val exported = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = WebSettingsDocument.export(this@WebShellActivity)
                    if (!pageAccess.accepts(result.ticket)) return@withContext false
                    checkNotNull(contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
                }.isSuccess
            }
            if (pageAccess.accepts(result.ticket)) result.reply.postMessage(settingsReply(result.id, exported))
        }
    }

    private fun settingsReply(id: Int, ok: Boolean, cancelled: Boolean = false): String =
        org.json.JSONObject().put("id", id).put("ok", ok).put("cancelled", cancelled).toString()

    private val fileChooser = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val (ticket, callback) = fileChooserCallback ?: return@registerForActivityResult
        fileChooserCallback = null
        if (!pageAccess.accepts(ticket) || result.resultCode != Activity.RESULT_OK) {
            callback.onReceiveValue(null)
            return@registerForActivityResult
        }
        val data = result.data
        val picked: List<Uri> = when {
            data == null -> emptyList()
            data.clipData != null -> {
                val clip = data.clipData!!
                (0 until clip.itemCount).mapNotNull { index -> clip.getItemAt(index).uri }
            }
            data.data != null -> listOf(data.data!!)
            else -> emptyList()
        }
        if (picked.isEmpty() || picked.any { it.scheme != "content" }) {
            callback.onReceiveValue(null)
            return@registerForActivityResult
        }
        lifecycleScope.launch {
            val staged = withContext(Dispatchers.IO) {
                val entries = picked.map { uri ->
                    UploadEntry(displayName(uri)) { contentResolver.openInputStream(uri) }
                }
                uploadStaging.stage(entries)
            }
            if (!pageAccess.accepts(ticket)) {
                if (staged is WebUploadStaging.Result.Ok) staged.files.forEach { it.delete() }
                callback.onReceiveValue(null)
                return@launch
            }
            when (staged) {
                is WebUploadStaging.Result.Ok -> callback.onReceiveValue(
                    staged.files.map {
                        FileProvider.getUriForFile(this@WebShellActivity, packageName + ".webfiles", it)
                    }.toTypedArray(),
                )
                is WebUploadStaging.Result.Failed -> {
                    Log.w(TAG, "file chooser staging failed: " + staged.reason)
                    toast("附件读取失败：" + staged.reason)
                    callback.onReceiveValue(null)
                }
            }
        }
    }

    private val mediaPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        mediaDialogOpen = false
        val pending = pendingMediaPermission ?: return@registerForActivityResult
        pendingMediaPermission = null
        if (pageAccess.accepts(pending.ticket) && pending.plan.androidPermissions.all {
                checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED
            }) {
            pending.request.grant(pending.plan.resources.toTypedArray())
        } else pending.request.deny()
    }

    private val deckPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        publishPermissionChange()
    }

    private val deckPermissionRequests by lazy {
        DeckPermissionRequests(this, { deckPermissionLauncher.launch(it) })
    }

    internal fun requestVendorWake(connections: PhoneConnectionSettings, enabled: Boolean) {
        val ticket = pageAccess.ticket ?: return
        connections.requestVendorWake(enabled, { pageAccess.accepts(ticket) }, ::publishPermissionChange)
    }

    private fun publishPermissionChange() {
        if (::webView.isInitialized && onLoopbackPage) {
            webView.evaluateJavascript("window.dispatchEvent(new Event('deck-permissions-changed'))", null)
        }
    }

    private var deferredLocalEntry = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        deferredLocalEntry = com.meixu6693.dshdeck.remote.RemoteActivity.preferred(this)
        // Direct links and process restoration can bypass MainActivity.
        DeckRecovery.local(this)
        lifecycleScope.launch {
            val phone = com.meixu6693.dshdeck.cap.phone.PhoneServices.of(this@WebShellActivity)
            kotlinx.coroutines.flow.combine(phone.shellManager.root.state, phone.shellManager.shizuku.state,
                phone.hub.shell, phone.shellControl.status) { _, _, _, _ -> Unit }.collect { publishPermissionChange() }
        }
        val listener = { runOnUiThread { dispatchPendingShare() } }
        shareListener = listener
        ShareIntake.addListener(listener)
        enableEdgeToEdge()
        buildShellRoot()
        lifecycleScope.launch(Dispatchers.IO) { publishVoiceShortcut() }
        observePhoneRecovery()
        observeHost()
        // Prepare the empty WebView while the host starts. Only startShell may load the first URL.
        root.post {
            if (!isFinishing && !isDestroyed && endpoint == null && !::webView.isInitialized) {
                attachWebView()
            }
        }
    }

    private val interactionOwner = Any()
    private var handoffWatch: Job? = null
    private val voicePage = VoicePageActivity()

    // The same DSH page receives both pending requests and their answers. Keep it
    // responsive while a turn runs outside Deck, then resume the idle pause policy.
    private fun updatePageActivity(change: () -> Unit) {
        val wasActive = voicePage.active
        change()
        if (wasActive == voicePage.active || rendererGone || !::webView.isInitialized || isDestroyed) return
        if (voicePage.active) webView.onResume() else webView.onPause()
    }

    private fun revokePageAccess() {
        if (::webView.isInitialized) devicePanel.revoke(webView)
        handoffWatch?.cancel()
        handoffWatch = null
        WebApprovals.clear(interactionOwner)
        updatePageActivity { voicePage.running = false; voicePage.pending = false }
        pageAccess.revoke()
        composer.value = null
    }

    private fun observePhoneRecovery() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                launch {
                    // 页面可能先挂载卡片再上报当前会话。只通知重读，授权仍由原生桥逐次核对。
                    combine(WebPhoneTurns.takeoverChanges, composer) { _, _ -> Unit }.collect {
                        if (::webView.isInitialized && !rendererGone && onLoopbackPage) {
                            webView.evaluateJavascript("window.dispatchEvent(new Event('deck-takeover-changed'))", null)
                        }
                    }
                }
                combine(PhoneRecoveryPrompt.current, composer) { request, visible ->
                    request?.takeIf { it.session == phoneWire(visible) }
                }.collectLatest { request ->
                    if (request == null) return@collectLatest
                    val ticket = pageAccess.ticket ?: return@collectLatest
                    fun answer(confirmed: Boolean) {
                        if (pageAccess.accepts(ticket) && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                            PhoneRecoveryPrompt.answer(request, phoneWire(), confirmed)
                        }
                    }
                    val dialog = android.app.AlertDialog.Builder(this@WebShellActivity)
                        .setTitle(R.string.harness_phone_recovery_title)
                        .setMessage(request.app + "\n\n" + getString(R.string.harness_phone_recovery_confirm))
                        .setPositiveButton(android.R.string.ok) { _, _ -> answer(true) }
                        .setNegativeButton(android.R.string.cancel) { _, _ -> answer(false) }
                        .setOnCancelListener { answer(false) }
                        .show()
                    try {
                        awaitCancellation()
                    } finally {
                        dialog.dismiss()
                    }
                }
            }
        }
    }

    private val microphonePrompt = PreviewVoice.MicrophonePrompt { requestPreviewMicrophone() }

    private fun requestPreviewMicrophone() {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || mediaDialogOpen) {
            android.widget.Toast.makeText(this, R.string.overlay_voice_foreground, android.widget.Toast.LENGTH_LONG).show()
            return
        }
        deckPermissionRequests.request(DeckPermission.Microphone)
        android.widget.Toast.makeText(this, R.string.overlay_voice_repress, android.widget.Toast.LENGTH_LONG).show()
    }

    private fun startShell(parsed: ShellEndpoint) {
        revokePageAccess()
        endpoint = parsed
        noticeState.value = null
        // 宿主就绪：进度条收尾，但页面还盖着，等 WebView 真的画出第一帧再撤。
        splashState.value = SplashState.Opening
        attachWebView()
        configureWebView(parsed)
        installBackHandler()
        android.util.Log.i("DeckStart", "loadUrl elapsedMs=${SystemClock.elapsedRealtime() - createdAt}")
        webView.loadUrl(parsed.url)
        armSplashWatchdog()
    }

    /**
     * 观察进程级宿主的状态：启动、就绪、失败、退出都由 [WebShellHostKeeper] 给出，
     * 页面不再自己起 host，也不会因为重建 Activity 就重来一遍。
     */
    private fun observeHost() {
        hostStateJob?.cancel()
        hostStateJob = lifecycleScope.launch {
            WebShellHostKeeper.state.collect { state -> onHostState(state) }
        }
    }

    private fun onHostState(state: HostState) {
        if (state !is HostState.Ready) healthJob?.cancel()
        when (state) {
            HostState.Stopped -> Unit
            is HostState.Starting -> onHostStarting(state)
            is HostState.Ready -> onHostReady(state)
            is HostState.Failed -> onHostFailed(state)
            is HostState.Exited -> onHostExited(state)
        }
    }

    /** 首次启动用整页；已有页面时（自动恢复）只给顶部一条轻提示，不盖掉页面。 */
    private fun onHostStarting(state: HostState.Starting) {
        if (::webView.isInitialized && endpoint != null) {
            noticeState.value = ShellNotice(
                message = if (state.rescue) "正在使用默认配置启动 DSH…" else "正在恢复连接…",
                hint = if (state.slow) "启动用时较长，就绪后将自动进入" else "DSH 服务正在重启",
                retryLabel = if (state.slow && !state.rescue) "用默认配置启动" else "重试",
                retryAction = {
                    if (state.slow && !state.rescue) WebShellHostKeeper.startDefaults(this)
                    else retryHost()
                },
            )
            return
        }
        // root.post 可能在 HostState 还停在 Stopped 时先跑掉，这里按状态流兜底，避免错过并行窗口。
        if (endpoint == null && !::webView.isInitialized && !isFinishing && !isDestroyed) {
            attachWebView()
        }
        splashState.value = SplashState.Starting
    }

    private fun onHostReady(state: HostState.Ready) {
        if (rendererGone) return
        if (state.rescue) toast("已用默认配置启动，可在设置中修复原配置")
        val parsed = ShellEndpoint.parse(state.endpoint)
        if (parsed == null) {
            onHostFailed(
                HostState.Failed(
                    title = "DSH Web 访问地址没能就绪",
                    detail = "dsh web 打出的地址不是 127.0.0.1 回环地址",
                    hint = "点「重试」重新启动宿主",
                ),
            )
            return
        }
        if (::webView.isInitialized && endpoint != null) {
            // 自动恢复/重连：换一个新的端口和 token 直接重新加载，不重建 Activity。
            revokePageAccess()
            endpoint = parsed
            blockedNavigations = 0
            noticeState.value = null
            probeNotice = null
            configureWebView(parsed)
            webView.loadUrl(parsed.url)
            watchHost(parsed)
            return
        }
        startShell(parsed)
        watchHost(parsed)
    }

    /** 宿主意外退出：把退出码、存活时长和最后一行输出一起说清楚，只提示一次。 */
    private fun onHostExited(state: HostState.Exited) {
        revokePageAccess()
        if (state.exit.expected) return
        probeNotice = null
        noticeState.value = ShellNotice(
            message = "连接已断开",
            hint = exitHint(state.exit),
            retryLabel = "重新连接",
            retryAction = { retryHost() },
        )
    }

    private fun onHostFailed(state: HostState.Failed) {
        splashState.value = SplashState.Failed(state.title, state.detail, state.hint)
        if (::webView.isInitialized && endpoint != null) {
            noticeState.value = ShellNotice(
                message = state.title,
                hint = state.detail.lineSequence().firstOrNull()?.take(120) ?: state.hint,
                retryLabel = "重试",
                retryAction = { retryHost() },
            )
            return
        }
    }

    private fun repairSettings() {
        val activity = this
        lifecycleScope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                org.json.JSONObject(WebSettingsDocument.handle(activity,
                    org.json.JSONObject().put("id", 0).put("action", "read")))
            }
            if (!snapshot.optBoolean("ok")) { toast("无法读取配置文件"); return@launch }
            val editor = android.widget.EditText(activity).apply {
                setSingleLine(false)
                minLines = 5
                maxLines = 14
                typeface = android.graphics.Typeface.MONOSPACE
                setText(snapshot.getString("text"))
            }
            val previous = withContext(Dispatchers.IO) { WebSettingsDocument.previous(activity) }
            val dialog = android.app.AlertDialog.Builder(activity)
                .setTitle("修复 cordis.patch.yml").setView(editor)
                .setPositiveButton("保存并重启", null).setNegativeButton("取消", null)
                .apply { if (previous != null) setNeutralButton("载入上次保存前的配置", null) }
                .show()
            dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener { editor.setText(previous) }
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener { button ->
                button.isEnabled = false
                val request = org.json.JSONObject().put("id", 0).put("action", "save")
                    .put("revision", snapshot.getString("revision")).put("text", editor.text.toString())
                lifecycleScope.launch {
                    val result = withContext(Dispatchers.IO) {
                        org.json.JSONObject(WebSettingsDocument.handle(activity, request))
                    }
                    if (result.optBoolean("ok")) { dialog.dismiss(); retryHost() }
                    else {
                        editor.error = when (val reason = result.optString("error")) {
                            "changed" -> "文件已变更，请重新打开"
                            "" -> "保存失败"
                            else -> reason
                        }
                        button.isEnabled = true
                    }
                }
            }
        }
    }

    private fun retryHost() {
        probeNotice = null
        noticeState.value = null
        splashState.value = SplashState.Starting
        WebShellHostKeeper.restart(this)
    }

    /** 退出提示：code=0 与异常退出分开说，附最后一行宿主输出（token 已打码）。 */
    private fun exitHint(exit: WebShellHost.Exit): String {
        val uptime = formatUptime(exit.uptimeMs)
        val head = if (exit.code == 0) {
            "DSH 服务被环境终止了（code=0，已运行 " + uptime + "）"
        } else {
            "DSH 服务意外退出（code=" + exit.code + "，已运行 " + uptime + "）"
        }
        val last = exit.lastLines.lastOrNull { it.isNotBlank() }?.take(120)
        return if (last == null) head else head + "\n" + last
    }

    private fun formatUptime(ms: Long): String {
        val seconds = (ms / 1000).coerceAtLeast(0)
        return when {
            seconds < 60 -> seconds.toString() + " 秒"
            seconds < 3600 -> (seconds / 60).toString() + " 分 " + (seconds % 60) + " 秒"
            else -> (seconds / 3600).toString() + " 小时 " + ((seconds % 3600) / 60) + " 分"
        }
    }

    /**
     * 探活只是「进程还在但不响应」的兜底；真正的退出由 [WebShellHostKeeper] 观察进程给出。
     * 一次本机回环超时不算断线：连续 [HostHealthTracker.FAILURES_TO_DOWN] 次才提示，
     * 任意一次成功就清掉提示。页面停止时取消定时器，重新可见时立刻补探一次。
     */
    private fun watchHost(parsed: ShellEndpoint) {
        healthJob?.cancel()
        health.reset()
        healthJob = lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    if (!rendererGone) probeHost(parsed)
                    delay(PROBE_INTERVAL_MS)
                }
            }
        }
    }

    private suspend fun probeHost(parsed: ShellEndpoint) {
        val reachable = ShellProbe.reachable(parsed)
        if (health.onProbe(reachable) && noticeState.value == null) {
            // 已有更具体的提示（宿主退出、启动失败）时不覆盖
            val notice = ShellNotice(
                message = "连接已断开",
                hint = "DSH 服务没有响应",
                retryLabel = "重新连接",
                retryAction = { retryHost() },
            )
            probeNotice = notice
            noticeState.value = notice
        }
        if (reachable && probeNotice != null && noticeState.value === probeNotice) {
            probeNotice = null
            noticeState.value = null
        }
    }

    /**
     * 搭一次界面骨架：root + 盖在上面的启动页 + 顶部提示条。
     *
     * 启动页和 WebView 不再互相替换：WebView 之后插到 root 的第 0 层（启动页下面），
     * 页面画出第一帧才把启动页淡出，中间不会露出空白 WebView。
     */
    private fun buildShellRoot() {
        if (::root.isInitialized) return
        val background = ContextCompat.getColor(this, R.color.deck_bg)
        root = FrameLayout(this).apply { setBackgroundColor(background) }
        val splash = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnLifecycleDestroyed(this@WebShellActivity))
            setContent {
                DeckTheme(dark = appearanceDark(), reduceMotion = animationsOff(this@WebShellActivity)) {
                    val host by WebShellHostKeeper.state.collectAsState()
                    val starting = host as? HostState.Starting
                    WebShellSplash(
                        state = splashState.value,
                        starting = starting,
                        onDefaults = { WebShellHostKeeper.startDefaults(this@WebShellActivity) },
                        onRetry = { retryHost() },
                        onClose = { finish() },
                        onRepair = ::repairSettings,
                    )
                }
            }
        }
        splashView = splash
        root.addView(
            splash,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )
        splashGate.markShown(SystemClock.elapsedRealtime(), WebShellHostKeeper.state.value is HostState.Ready)
        noticeView = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnLifecycleDestroyed(this@WebShellActivity))
            setContent {
                DeckTheme(dark = appearanceDark(), reduceMotion = animationsOff(this@WebShellActivity)) {
                    wakeVoice.value?.let { wake ->
                        if (!wake.closed) WakeVoicePanel(wake)
                    }
                    if (vendorWakeSettings.value) {
                        com.meixu6693.dshdeck.capsule.ui.VendorWakeDialog(
                            onAccessibility = { deckPermissionRequests.request(DeckPermission.Accessibility) },
                            onMicrophone = { deckPermissionRequests.request(DeckPermission.Microphone) },
                            onClose = {
                                vendorWakeSettings.value = false
                                publishPermissionChange()
                            },
                        )
                    }
                    ShellNoticeBar(
                        notice = noticeState.value,
                        onRetry = { noticeState.value?.retryAction?.invoke() },
                    )
                }
            }
        }
        root.addView(
            noticeView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.TOP
            },
        )
        setContentView(root)
        // 页面首帧之前先按 App 外观定一次系统栏图标,避免深色界面里短暂出现看不清的图标。
        applySurfaceColor(null)
    }

    /** 宿主已运行时，首帧提交后即可淡出启动页。 */
    private val createdAt = SystemClock.elapsedRealtime()

    private fun hideSplash() {
        val view = splashView ?: return
        if (!splashGate.canHide(SystemClock.elapsedRealtime())) {
            root.postDelayed({ hideSplash() }, 60)
            return
        }
        splashView = null
        android.util.Log.i("DeckStart", "splashHideMs=${SystemClock.elapsedRealtime() - createdAt}")
        val duration = if (animationsOff(this)) 0L else 220L
        view.animate().alpha(0f).setDuration(duration).withEndAction {
            runCatching { root.removeView(view) }
        }.start()
    }

    /** 页面迟迟画不出来时的兜底：25 秒后也撤掉启动页，把报错/空白交给页面自己说。 */
    private fun armSplashWatchdog() {
        root.postDelayed({
            if (splashView != null) {
                Log.w(TAG, "page did not paint in time; revealing WebView")
                hideSplash()
            }
        }, SPLASH_WATCHDOG_MS)
    }


    /** WebView 插到启动页下面；和 host 启动并行，页面出来时立刻能画。 */
    private fun attachWebView() {
        if (::webView.isInitialized) return
        val background = ContextCompat.getColor(this, R.color.deck_bg)
        webView = WebView(this).apply {
            overScrollMode = View.OVER_SCROLL_NEVER
            setBackgroundColor(background)
            isFocusable = true
            isFocusableInTouchMode = true
        }
        gestureHost = EdgeGestureHost(this).apply {
            // inset 让出来的顶部/底部条带露的就是这个底色,页面画出第一帧后由 applyPageSurface() 换成页面底色。
            setBackgroundColor(background)
            addView(webView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            horizontalCapture = { pageCapturesHorizontal }
            onGestureStart = { pageCapturesHorizontal = false }
            listener = EdgeGestureHost.Listener { gesture ->
                when (gesture) {
                    EdgeGestureHost.Gesture.SwipeRight -> requestNavigation("right")
                    EdgeGestureHost.Gesture.SwipeLeft -> requestNavigation("left")
                }
            }
        }
        root.addView(
            gestureHost,
            0,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )
        observeInsets()
        android.util.Log.i("DeckStart", "attachWebView elapsedMs=${SystemClock.elapsedRealtime() - createdAt}")
        prepareWebView()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun prepareWebView() {
        ShellPage.configure(webView, allowContent = true)
        WebDevtools.configureWebViewDebugging()
        if (BuildConfig.DEBUG) {
            // 只有 AOSP ATD 模拟器的 WebView 硬件合成会黑屏。以前对所有 debug 包都强制软件层,
            // 真机上等于把 3200×2136 的整页渲染压回 CPU,滑动手感会差一个数量级。
            if (needsSoftwareRenderer()) {
                webView.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            }
        }

        webView.webViewClient = ShellWebViewClient()
        webView.webChromeClient = ShellChromeClient()
        android.util.Log.i("DeckStart", "prepareWebView elapsedMs=${SystemClock.elapsedRealtime() - createdAt}")
    }

    /** endpoint 相关的部分：下载 blob 的 origin 和注入脚本的作用域都要等真实地址。 */
    private fun configureWebView(ep: ShellEndpoint) {
        webView.addJavascriptInterface(
            DeckShellBridge(
                activity = this,
                authorized = pageAccess::authorized,
                permissions = { deckPermissionRequests },
                bridgeOnShell = ::bridgeOnShell,
                capture = { pageCapturesHorizontal = it },
                showSettings = ::openSystemSettings,
                evaluate = webView::evaluateJavascript,
            ),
            BRIDGE_NAME,
        )
        downloadScript?.remove()
        downloadScript = WebDownloads.install(this, webView, setOf(ep.origin))
        installShellScript(ep)
    }

    /** document-start 注入 deck-shell.js;WebView 不支持时退回 onPageStarted 注入。 */
    private fun installShellScript(ep: ShellEndpoint) {
        val proof = pageAccess.configure(ep.origin)
        devicePanel.install(webView, ep.origin) {
            !isDestroyed && !isFinishing && pageAccess.authorized(proof)
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            fun listen(name: String, action: (String, androidx.webkit.JavaScriptReplyProxy, Any) -> Unit) {
                WebViewCompat.removeWebMessageListener(webView, name)
                WebViewCompat.addWebMessageListener(webView, name, setOf(ep.origin)) {
                    _, message, origin, mainFrame, reply ->
                    val ticket = pageAccess.ticket ?: return@addWebMessageListener
                    if (!mainFrame || !ep.matches(origin) || !pageAccess.authorized(proof) || isDestroyed) {
                        return@addWebMessageListener
                    }
                    val text = runCatching { message.data }.getOrNull() ?: return@addWebMessageListener
                    action(text, reply, ticket)
                }
            }
            listen("DeckLocationPicker") { raw, _, ticket ->
                if (raw == "open" && pageAccess.accepts(ticket)) {
                    com.meixu6693.dshdeck.remote.RemoteActivity.chooseFromLocal(this) { pageAccess.accepts(ticket) }
                }
            }
            // Android Use before 0.6.17-dev.19 sent callId here. Keep the old request display-only.
            listen("DeckPhoneHandoffBridge") { raw, _, ticket ->
                if (raw.length <= 2048) runCatching { org.json.JSONObject(raw) }.getOrNull()?.let {
                    showPhoneHandoff(it.opt("sessionId"), it.opt("callId"), ticket)
                }
            }
            listen("DeckPreviewSessions") { raw, reply, ticket ->
                val update = runCatching { org.json.JSONObject(raw) }.getOrNull()
                if (update?.opt("watchHandoff") is Boolean && raw.length < 64) {
                    handoffWatch?.cancel()
                    handoffWatch = if (!update.optBoolean("watchHandoff")) null else
                        WebPhoneTurns.watchHandoff(lifecycleScope, { wire, _ ->
                            val host = WebShellHostKeeper.current()
                            host != null && host.webPhoneHostId == wire.substringBefore('.') &&
                                ShellEndpoint.parse(host.endpoint)?.origin == ep.origin
                        }) { data ->
                            check(pageAccess.accepts(ticket) && !isDestroyed && !isFinishing)
                            reply.postMessage(data)
                        }
                    return@listen
                }
                if (update?.has("showHandoff") == true) {
                    showPhoneHandoff(update.opt("sessionId"), update.opt("showHandoff"), ticket)
                    return@listen
                }
                if (update?.opt("waiting") is Boolean && raw.length <= 65536) {
                    updatePageActivity { voicePage.pending = update.optBoolean("waiting") }
                    WebApprovals.update(interactionOwner, null, update) { answer ->
                        check(pageAccess.accepts(ticket) && !isDestroyed && !isFinishing)
                        reply.postMessage(answer)
                    }
                    return@listen
                }
                update?.optJSONArray("recent")?.let {
                    com.meixu6693.dshdeck.share.ShareEntryActivity.rememberTargets(this, it)
                }
                update?.optJSONArray("active")?.let { ids ->
                    updatePageActivity { voicePage.running = ids.length() > 0 }
                    PhonePreviewPopup.runningChanged(buildSet {
                        for (i in 0 until ids.length()) (ids.opt(i) as? String)?.let(::add)
                    })
                }
                val opened = update?.opt("opened") as? String
                val closed = update?.opt("closed") as? String
                val next = when {
                    !opened.isNullOrBlank() && opened.length <= 512 -> opened
                    closed != null && closed == activeComposer -> null
                    else -> activeComposer
                }
                if (next != activeComposer) {
                    if (next != null && next.matches(Regex("[a-zA-Z0-9_-]{1,128}")) &&
                        WebShellHostKeeper.current()?.rescue == false) {
                        sessionPrefs.edit().putString(sessionKey, next).apply()
                    }
                    composer.value = next
                }
            }
            WebViewCompat.removeWebMessageListener(webView, "DeckRescueBridge")
            val recovery = WebShellHostKeeper.current()?.takeIf { it.rescue && it.endpoint == ep.url }
            if (recovery != null) {
                listen("DeckRescueBridge") { raw, reply, ticket ->
                    fun active() = pageAccess.accepts(ticket) && WebShellHostKeeper.current() === recovery
                    val request = WebSettingsDocument.parse(raw) ?: return@listen
                    if (!active()) return@listen
                    if (request.optString("action") == "restart") {
                        revokePageAccess()
                        retryHost()
                        return@listen
                    }
                    lifecycleScope.launch {
                        val result = withContext(Dispatchers.IO) {
                            if (!active()) return@withContext null
                            WebRescueDocument.handle(this@WebShellActivity, request, ::active)
                        }
                        if (result != null && active()) reply.postMessage(result)
                    }
                }
            }
            listen("DeckSettingsDocumentBridge") { raw, reply, ticket ->
                val request = WebSettingsDocument.parse(raw) ?: return@listen
                val id = request.getInt("id")
                if (request.optString("action") == "export") {
                    if (settingsExportReply != null) {
                        reply.postMessage(settingsReply(id, ok = false))
                    } else {
                        settingsExportReply = Export(ticket, id, reply)
                        runCatching { settingsExport.launch(WebSettingsDocument.FILE_NAME) }.onFailure {
                            settingsExportReply = null
                            reply.postMessage(settingsReply(id, ok = false))
                        }
                    }
                } else {
                    lifecycleScope.launch {
                        val response = withContext(Dispatchers.IO) {
                            if (!pageAccess.accepts(ticket)) return@withContext null
                            WebSettingsDocument.handle(this@WebShellActivity, request)
                        } ?: return@launch
                        if (!pageAccess.accepts(ticket)) return@launch
                        val reason = org.json.JSONObject(response).optString("error")
                        if (reason.isNotEmpty() && reason != "changed") toast(reason)
                        reply.postMessage(response)
                    }
                }
            }
        }
        shellScript?.remove()
        shellScript = null
        documentStartScript = null
        val installer = runCatching {
            ShellPage.installer(this)
        }.getOrNull()
        if (installer == null) {
            Log.e(TAG, "Missing WebShell script")
            return
        }
        val script = "$installer(\"${ep.origin}\",\"$proof\");"
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            shellScript = runCatching {
                WebViewCompat.addDocumentStartJavaScript(webView, script, setOf(ep.origin))
            }.getOrNull()
        }
        if (shellScript == null) documentStartScript = script
    }

    /**
     * 状态栏 / 导航栏 / 输入法 inset 施加在 [gestureHost] 上,不是 webView 上。
     *
     * Android WebView 不认 View padding:Chromium 的 AwLayoutSizer 直接按 MeasureSpec 排网页,
     * 不减 padding。以前把 padding 写在 webView 上,页面视口仍是整块屏幕(实测 innerWidth 384 /
     * innerHeight 853,满屏),DSH 的 40 CSS px 页头正好压在 43 CSS px 的透明状态栏里,
     * 顶部按钮落在状态栏窗口的触摸区里点不到。
     *
     * gestureHost 是普通 FrameLayout,它的 padding 会真正缩小给子 View 的 MeasureSpec,
     * 网页视口随之让出安全区;底部同时让开导航栏和输入法(取较大者),输入框不会被键盘盖住。
     */
    private fun observeInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(gestureHost) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val imeShown = insets.isVisible(WindowInsetsCompat.Type.ime())
            val bottom = maxOf(bars.bottom, imeBottom)
            if (view.paddingLeft != bars.left || view.paddingTop != bars.top ||
                view.paddingRight != bars.right || view.paddingBottom != bottom
            ) {
                view.setPadding(bars.left, bars.top, bars.right, bottom)
            }
            if (imeShown != imeVisible) {
                imeVisible = imeShown
                updateGestureEnabled()
            }
            insets
        }
        ViewCompat.requestApplyInsets(gestureHost)
    }

    /**
     * 让顶部/底部条带与系统栏图标跟页面底色对齐。
     *
     * 只在原生这边用:读一次 body 的计算样式,不碰页面 DOM、不加桥方法。取不到颜色就回退 [R.color.deck_bg]。
     */
    private fun applyPageSurface() {
        if (!::webView.isInitialized || rendererGone || endpoint == null) return
        webView.evaluateJavascript(PAGE_SURFACE_JS) { value ->
            runOnUiThread {
                if (rendererGone) return@runOnUiThread
                applySurfaceColor(parseCssColor(value))
            }
        }
    }

    /** [color] 为 null 时按 App 外观回退;系统栏图标的深浅跟着这个底色走,浅底用深色图标。 */
    private fun applySurfaceColor(color: Int?) {
        if (!::root.isInitialized) return
        val surface = color ?: ContextCompat.getColor(this, R.color.deck_bg)
        root.setBackgroundColor(surface)
        if (::gestureHost.isInitialized) gestureHost.setBackgroundColor(surface)
        val light = color?.let(::isLightColor) ?: !isAppDark()
        WindowInsetsControllerCompat(window, root).apply {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
    }

    private fun isAppDark(): Boolean = when (FeatureFlags.get(this).themeMode()) {
        ThemeMode.System -> (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }

    /** 近似相对亮度,只用来决定系统栏图标用深色还是浅色。 */
    private fun isLightColor(color: Int): Boolean {
        val luminance = (0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)) / 255.0
        return luminance > 0.5
    }

    /** 解析 getComputedStyle 回来的 rgb()/rgba();透明或认不出时返回 null,交给回退色。 */
    private fun parseCssColor(raw: String?): Int? {
        val text = raw?.trim()?.removeSurrounding("\"").orEmpty()
        if (text.isEmpty() || text == "null" || text == "transparent") return null
        val match = CSS_COLOR.find(text) ?: return null
        val red = match.groupValues[1].toIntOrNull() ?: return null
        val green = match.groupValues[2].toIntOrNull() ?: return null
        val blue = match.groupValues[3].toIntOrNull() ?: return null
        val alpha = match.groupValues[4].toDoubleOrNull() ?: 1.0
        if (alpha <= 0.0) return null
        return Color.rgb(red.coerceIn(0, 255), green.coerceIn(0, 255), blue.coerceIn(0, 255))
    }

    private fun installBackHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    fullscreenVideo -> hideFullscreenVideo()
                    else -> requestNavigationBack()
                }
            }
        })
    }

    private fun requestNavigationBack() {
        if (rendererGone || !::webView.isInitialized) {
            pageBackFallback()
            return
        }
        ShellPage.back(webView) {
            if (!rendererGone && !isDestroyed) pageBackFallback()
        }
    }

    private fun requestNavigation(direction: String) {
        if (rendererGone || !::webView.isInitialized) return
        ShellPage.swipe(webView, direction)
    }

    private fun pageBackFallback() {
        // Main page back returns to the launcher; it must not kill the host process.
        if (!rendererGone && ::webView.isInitialized && webView.canGoBack()) webView.goBack()
        else moveTaskToBack(true)
    }

    private fun displayName(uri: Uri): String {
        return runCatching {
            contentResolver.query(
                uri,
                arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment ?: "upload.bin"
    }

    private fun updateGestureEnabled() {
        if (!::gestureHost.isInitialized) return
        gestureHost.setGesturesEnabled(!imeVisible && !fullscreenVideo && !rendererGone)
    }

    private fun showLoadNotice(message: String) {
        noticeState.value = ShellNotice(message, "页面没有加载出来", "重新加载", retryAction = { webView.reload() })
    }

    private fun openSystemSettings() {
        val details = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null),
        )
        if (startSafely(details)) return
        if (startSafely(Intent(Settings.ACTION_SETTINGS))) return
        toast("打不开系统设置")
    }

    private fun openExternally(uri: Uri) {
        // DSH preopens about:blank during the click, then navigates to the authorization URL.
        // This placeholder belongs to WebView and must never reach Android's activity resolver.
        if (uri.scheme.equals("about", ignoreCase = true)) return
        if (uri.scheme == "intent") {
            openIntentUri(uri.toString())
            return
        }
        val port = endpoint?.port
        if (port != null && WebPageLinks.requiresSignInView(uri.toString(), port)) {
            startActivity(WebPageActivity.intent(this, uri.toString(), port))
            return
        }
        if (!startSafely(Intent(Intent.ACTION_VIEW, uri))) toast("没有可以打开这个链接的应用")
    }

    private fun openIntentUri(raw: String) {
        val parsed = runCatching { Intent.parseUri(raw, Intent.URI_INTENT_SCHEME) }.getOrNull()
        if (parsed == null || !startSafely(parsed)) toast("没有可以打开这个链接的应用")
    }

    private fun startSafely(intent: Intent): Boolean = try {
        startActivity(intent)
        true
    } catch (failure: ActivityNotFoundException) {
        false
    } catch (failure: SecurityException) {
        false
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun hideFullscreenVideo() {
        val view = customView ?: return
        customView = null
        fullscreenVideo = false
        root.removeView(view)
        WindowInsetsControllerCompat(window, root).show(WindowInsetsCompat.Type.systemBars())
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        updateGestureEnabled()
    }

    /** 页面侧问原生要动作时,只在回环页面上执行。 */
    /** 有分享在等时让页面弹导入框;页面没就绪就等 onPageFinished。 */
    private fun dispatchPendingShare() {
        if (!ShareIntake.hasPending()) return
        if (!::webView.isInitialized || rendererGone || !onLoopbackPage) return
        webView.evaluateJavascript(
            "window.dispatchEvent(new CustomEvent('deck-share:pending'))",
            null,
        )
    }

    private fun bridgeOnShell(action: () -> Unit) {
        val ticket = pageAccess.ticket ?: return
        runOnUiThread {
            if (!pageAccess.accepts(ticket)) return@runOnUiThread
            if (rendererGone || !::webView.isInitialized) return@runOnUiThread
            val ep = endpoint ?: return@runOnUiThread
            val current = webView.url ?: return@runOnUiThread
            val uri = runCatching { Uri.parse(current) }.getOrNull() ?: return@runOnUiThread
            if (ep.matches(uri)) action()
        }
    }

    private fun showPhoneHandoff(session: Any?, callId: Any?, ticket: Any) {
        val live = WebPhoneTurns.awaitingHandoff.value ?: return
        if (session !is String || callId != live.callId) return
        WebApprovals.showHandoff(this, interactionOwner, live) {
            pageAccess.accepts(ticket) && phoneWire(session) == live.session
        }
    }

    /** AOSP ATD / 模拟器才需要软件层兜底；真机一律走硬件渲染。 */
    private fun needsSoftwareRenderer(): Boolean {
        val hardware = Build.HARDWARE.lowercase()
        val fingerprint = Build.FINGERPRINT.lowercase()
        val model = Build.MODEL.lowercase()
        return hardware.contains("ranchu") || hardware.contains("goldfish") ||
            fingerprint.startsWith("generic") || fingerprint.contains("emulator") ||
            model.contains("sdk_gphone") || model.contains("aosp on")
    }

    private inner class ShellWebViewClient : WebViewClient() {

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val ep = endpoint ?: return true
            val uri = request.url
            if (ep.matches(uri)) return false
            if (request.isForMainFrame) openExternally(uri)
            return true
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            revokePageAccess()
            super.onPageStarted(view, url, favicon)
            val ep = endpoint ?: return
            val uri = runCatching { Uri.parse(url) }.getOrNull()
            val scheme = uri?.scheme
            if (uri != null && (scheme == "http" || scheme == "https") && !ep.matches(uri)) {
                view.stopLoading()
                openExternally(uri)
                blockedNavigations += 1
                if (blockedNavigations <= 2) {
                    view.post { view.loadUrl(ep.url) }
                } else {
                    finish()
                }
                return
            }
            if (uri == null || !ep.matches(uri)) return
            pageAccess.begin(ep.origin)
            // The plugin consumes this once, only after DSH lists a live,
            // non-archived main session. Never store drafts or commands.
            resumeHint.set(sessionPrefs.getString(sessionKey, null)?.takeIf {
                WebShellHostKeeper.current()?.rescue == false
            }?.let { (SystemClock.elapsedRealtime() + 15_000L) to it })
            blockedNavigations = 0
            noticeState.value = null
            documentStartScript?.let { view.evaluateJavascript(it, null) }
        }

        override fun onPageCommitVisible(view: WebView, url: String) {
            super.onPageCommitVisible(view, url)
            val ep = endpoint ?: return
            val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return
            if (!ep.matches(uri)) return
            if (rendererGone || isDestroyed || isFinishing || view !== webView ||
                !pageAccess.commit(url, view.url)
            ) return
            if (!pageCommitLogged) {
                pageCommitLogged = true
                android.util.Log.i("DeckStart", "pageCommit elapsedMs=${SystemClock.elapsedRealtime() - createdAt}")
            }
            // 宿主每次重启都会换端口;旧端口留在 WebView 历史里时,返回键会把它当成外链
            // (端口不匹配)交给浏览器打开,结果是 ERR_CONNECTION_REFUSED 错误页。
            // 当前 endpoint 的主文档一提交就清空历史,返回键只在当前页面内走。
            view.clearHistory()
            // 首帧画出来就能采到页面底色,不必等整页加载完;条带颜色的切换越早越不显眼。
            applyPageSurface()
            // 主文档真的画出来了：撤掉启动页，用户看到的直接是页面。
            hideSplash()
        }


        override fun onPageFinished(view: WebView, url: String) {
            super.onPageFinished(view, url)
            val ep = endpoint ?: return
            val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return
            if (!ep.matches(uri)) return
            if (rendererGone || isDestroyed || isFinishing || view !== webView ||
                !pageAccess.commit(url, view.url)
            ) return
            applyPageSurface()
            // onPageCommitVisible 是首选；个别 WebView 不回调时这里兜底。
            hideSplash()
            dispatchPendingShare()
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            super.onReceivedError(view, request, error)
            if (!request.isForMainFrame) return
            revokePageAccess()
            showLoadNotice("页面加载失败（" + (error.description ?: error.errorCode) + "）")
        }

        override fun onReceivedHttpError(
            view: WebView,
            request: WebResourceRequest,
            errorResponse: WebResourceResponse,
        ) {
            super.onReceivedHttpError(view, request, errorResponse)
            if (!request.isForMainFrame) return
            if (errorResponse.statusCode >= 400) revokePageAccess()
            if (errorResponse.statusCode >= 400) showLoadNotice("页面返回 HTTP " + errorResponse.statusCode)
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            revokePageAccess()
            rendererGone = true
            releaseWebView(view)
            if (!intent.getBooleanExtra("recoveredRenderer", false)) {
                intent.putExtra("recoveredRenderer", true)
                recreate()
                return true
            }
            updateGestureEnabled()
            noticeState.value = ShellNotice(
                message = "页面进程已退出，需要重新打开 WebShell。",
                hint = "页面里的状态会丢失",
                retryLabel = "重新打开",
                retryAction = { recreate() },
            )
            return true
        }
    }

    private inner class ShellChromeClient : WebChromeClient() {

        override fun onShowFileChooser(
            webView: WebView,
            callback: ValueCallback<Array<Uri>>,
            params: WebChromeClient.FileChooserParams,
        ): Boolean {
            val ticket = pageAccess.ticket ?: return false
            if (fileChooserCallback != null) return false
            fileChooserCallback = Picker(ticket, callback)
            val intent = ShellPage.filePicker(params)
            return try {
                fileChooser.launch(intent)
                true
            } catch (failure: Exception) {
                Log.w(TAG, "file chooser failed", failure)
                fileChooserCallback = null
                callback.onReceiveValue(null)
                true
            }
        }

        override fun onPermissionRequest(request: PermissionRequest) {
            val ep = endpoint
            val uri = ep?.let { runCatching { Uri.parse(it.url) }.getOrNull() }
            val ticket = pageAccess.ticket
            if (uri == null || ticket == null) {
                request.deny()
                return
            }
            val origin = request.origin
            val plan = WebShellMediaPermission.plan(
                request.resources.toList(),
                WebShellMediaPermission.Origin(origin?.scheme, origin?.host, origin?.port ?: -1),
                WebShellMediaPermission.Origin(uri.scheme, uri.host, uri.port),
            )
            if (plan == null) {
                request.deny()
                return
            }
            val missing = plan.androidPermissions.filter {
                checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED
            }
            if (missing.isEmpty()) {
                request.grant(plan.resources.toTypedArray())
                return
            }
            if (mediaDialogOpen) {
                // One system permission dialog at a time; grant/deny the pending request below.
                request.deny()
                return
            }
            pendingMediaPermission = Media(ticket, request, plan)
            mediaDialogOpen = true
            runCatching { mediaPermissionLauncher.launch(missing.toTypedArray()) }.onFailure {
                mediaDialogOpen = false
                pendingMediaPermission = null
                request.deny()
            }
        }

        override fun onPermissionRequestCanceled(request: PermissionRequest) {
            if (pendingMediaPermission?.request === request) pendingMediaPermission = null
        }

        override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
            if (BuildConfig.DEBUG) Log.i(TAG, "Web console " + consoleMessage.messageLevel())
            return true
        }

        override fun onShowCustomView(view: View, callback: WebChromeClient.CustomViewCallback) {
            if (customView != null) {
                callback.onCustomViewHidden()
                return
            }
            customView = view
            customViewCallback = callback
            fullscreenVideo = true
            root.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            updateGestureEnabled()
            WindowInsetsControllerCompat(window, root).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }

        override fun onHideCustomView() {
            hideFullscreenVideo()
        }
    }

    private val resumeHint = java.util.concurrent.atomic.AtomicReference<Pair<Long, String>?>(null)
    private val sessionPrefs by lazy { getSharedPreferences("deck-local-session", MODE_PRIVATE) }
    private val sessionKey get() = com.meixu6693.dshdeck.cap.sandbox.GuestBackend.selected.id

    internal fun takeResumeSession(): String {
        val hint = resumeHint.getAndSet(null) ?: return ""
        return hint.second.takeIf { SystemClock.elapsedRealtime() < hint.first }.orEmpty()
    }

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) resumeHint.set(null)
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) resumeHint.set(null)
        return com.meixu6693.dshdeck.cap.phone.a11y.VolumeKeyDarkScreen.handle(event) || super.dispatchKeyEvent(event)
    }

    private fun releaseWebView(view: WebView) {
        (view.parent as? android.view.ViewGroup)?.removeView(view)
        view.destroy()
    }

    override fun onDestroy() {
        revokePageAccess()
        if (::webView.isInitialized && !rendererGone) releaseWebView(webView)
        shareListener?.let(ShareIntake::removeListener)
        shareListener = null
        super.onDestroy()
    }

    override fun onPause() {
        com.meixu6693.dshdeck.harness.DeckUpdateCoordinator.pause(this)
        wakeVoice.value?.let(PreviewVoice::cancelWake)
        wakeVoice.value = null
        PreviewVoice.detach(microphonePrompt)
        voicePage.foreground = false
        if (::webView.isInitialized && !rendererGone && !voicePage.active) webView.onPause()
        super.onPause()
    }

    private fun publishVoiceShortcut() {
        val manager = getSystemService(ShortcutManager::class.java) ?: return
        val label = getString(R.string.vendor_wake_short)
        runCatching {
            if (manager.dynamicShortcuts.any { it.id == WAKE_SETTINGS && it.shortLabel == label }) return
            val shortcut = ShortcutInfo.Builder(this, WAKE_SETTINGS)
                .setShortLabel(label)
                .setIcon(Icon.createWithResource(this, R.mipmap.ic_launcher))
                .setIntent(intent(this).setAction(WAKE_SETTINGS))
                .build()
            manager.addDynamicShortcuts(listOf(shortcut))
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == WebShellKeepAliveService.PICK_LOCATION || intent.action == WAKE_SETTINGS ||
            intent.hasExtra(com.meixu6693.dshdeck.assistant.VendorWake.EXTRA)) setIntent(intent)
    }

    override fun onPostResume() {
        super.onPostResume()
        if (com.meixu6693.dshdeck.assistant.VendorWake.consume(intent) &&
            FeatureFlags.get(this).vendorWake() && !vendorWakeSettings.value && wakeVoice.value?.closed != false) {
            wakeVoice.value = WakeVoice()
        }
        if (intent.action == WAKE_SETTINGS) {
            intent.action = null
            vendorWakeSettings.value = true
        }
        if (intent.action == WebShellKeepAliveService.PICK_LOCATION) {
            intent.action = null
            com.meixu6693.dshdeck.remote.RemoteActivity.chooseFromLocal(this, fromNotification = true) {
                !isFinishing && !isDestroyed
            }
        }
    }

    override fun onResume() {
        if (com.meixu6693.dshdeck.cap.sandbox.NativeDirectoryMounts.enabled && ::webView.isInitialized) {
            WebShellHostKeeper.current()?.phoneMounts?.checkAccess()
        }
        super.onResume()
        // Android may have recreated this activity behind the remote window.
        if (deferredLocalEntry && !com.meixu6693.dshdeck.remote.RemoteActivity.preferred(this)) {
            deferredLocalEntry = false
            if (com.meixu6693.dshdeck.setup.ui.ChannelSetup(this).completed) DeckRecovery.local(this)
        }
        com.meixu6693.dshdeck.harness.DeckUpdateCoordinator.resume(this)
        voicePage.foreground = true
        PreviewVoice.attach(microphonePrompt)
        if (WebShellHostKeeper.state.value is HostState.Ready && NotificationPermission.isBackported(this)) {
            WebShellKeepAliveService.start(this)
        }
        if (::webView.isInitialized && !rendererGone) {
            webView.onResume()
            publishPermissionChange()
            // 页面里可能刚切过深浅色,回到前台重新采一次底色。
            applyPageSurface()
        }
    }


    /** 兜底条:顶部一条可见的提示 + 重试,不会静默回到旧界面。 */
    @Composable
    private fun ShellNoticeBar(
        notice: ShellNotice?,
        onRetry: () -> Unit,
    ) {
        val colors = DeckTheme.colors
        val reduceMotion = DeckTheme.reduceMotion
        AnimatedVisibility(
            visible = notice != null,
            enter = slideInVertically(animationSpec = edgeMotion(reduceMotion)) { -it } +
                fadeIn(edgeMotion(reduceMotion)),
            exit = fadeOut(edgeMotion(reduceMotion)),
        ) {
            if (notice != null) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .testTag("deck-shell-notice")
                        .windowInsetsPadding(WindowInsets.statusBars)
                        .padding(horizontal = DeckSpace.S12, vertical = DeckSpace.S8)
                        .clip(DeckShapes.Card)
                        .background(colors.surface)
                        .padding(start = DeckSpace.S16, end = DeckSpace.S4, top = DeckSpace.S8, bottom = DeckSpace.S8),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(notice.message, style = DeckType.Caption, color = colors.ink, maxLines = 2)
                        Text(notice.hint, style = DeckType.Hint, color = colors.ink3, maxLines = 2)
                    }
                    if (WebShellHostKeeper.state.value is HostState.Failed) {
                        TextButton(onClick = ::repairSettings) { Text("修复配置") }
                    }
                    TextButton(onClick = onRetry) { Text(notice.retryLabel, style = DeckType.Label) }
                }
            }
        }
    }

    private class ShellNotice(
        val message: String,
        val hint: String,
        val retryLabel: String,
        val retryAction: () -> Unit,
    )

    companion object {
        private const val TAG = "DeckWebShell"
        private const val BRIDGE_NAME = "DeckNative"

        /** 只读一次页面底色:body 透明时退到 html,都取不到返回空串,由原生回退 deck_bg。 */
        private val PAGE_SURFACE_JS = """
            (function () {
              try {
                var color = getComputedStyle(document.body).backgroundColor;
                if (!color || color === "rgba(0, 0, 0, 0)" || color === "transparent") {
                  color = getComputedStyle(document.documentElement).backgroundColor;
                }
                return String(color || "");
              } catch (error) {
                return "";
              }
            })()
        """.trimIndent()

        private val CSS_COLOR = Regex("""rgba?\(\s*(\d{1,3})\s*,\s*(\d{1,3})\s*,\s*(\d{1,3})\s*(?:,\s*([0-9.]+)\s*)?\)""")

        private const val WAKE_SETTINGS = "com.meixu6693.dshdeck.VOICE_WAKE_SETTINGS"
        private const val SIDEBAR_TIMEOUT_MS = 900L

        /** 探活间隔与单次超时；连续 3 次失败（约 15s）才判断开。 */
        private const val PROBE_INTERVAL_MS = 5_000L
        /** 页面迟迟画不出来时，启动页最多盖这么久。 */
        private const val SPLASH_WATCHDOG_MS = 25_000L

        @JvmStatic
        fun intent(context: Context): Intent = Intent(context, WebShellActivity::class.java)
    }
}

/** 边缘面板/兜底条的动效:关掉动画时直接到位。 */
private fun <T> edgeMotion(reduceMotion: Boolean): FiniteAnimationSpec<T> =
    if (reduceMotion) snap() else tween(DeckMotion.PAGE_MS, easing = DeckMotion.Decelerate)
