package com.meixu6693.dshdeck.webshell

import android.annotation.SuppressLint
import android.app.Activity
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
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
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.ui.theme.DeckShapes
import com.meixu6693.dshdeck.ui.theme.DeckSpace
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import android.content.res.Configuration
import android.webkit.ConsoleMessage
import androidx.core.content.FileProvider
import java.io.File
import com.meixu6693.dshdeck.settings.FeatureFlags
import com.meixu6693.dshdeck.settings.ThemeMode
import com.meixu6693.dshdeck.ui.theme.DeckType
import com.meixu6693.dshdeck.ui.theme.animationsOff
import com.meixu6693.dshdeck.ui.theme.appearanceDark
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * WebShell 的主界面:整屏 WebView 承载本机 DSH 页面。
 *
 * - 只接受 http://127.0.0.1:<port> 的 endpoint;页面里的原生桥只有 [DeckShellBridge] 那六个
 *   白名单方法,没有通用原生调用;桥只在回环页面里生效。
 * - 任意横向滑动 → window.DeckShellNav.swipe(方向);tab/页面返回/侧栏优先级由 dsh-deck-touch 决定。
 * - 返回键:先关快捷面板,再交给 DeckShellNav.back(),最后才回后台。
 * - 状态栏 / 底部条透明,页面按系统栏和输入法 inset 让出安全区。
 * - 文件选择、下载、外链(Custom Tabs)是最小实现。
 *
 * 正式入口由 MainActivity 拉起:不带 endpoint 时由 [WebShellHost] 启动 DSH Web host,拿到带 token 的
 * 回环地址后加载;启动失败停在整页报错上。debug 构建里 WebShellDebugActivity 仍可带本地测试页或 adb 传的
 * endpoint 直接打开。
 */
class WebShellActivity : ComponentActivity() {

    private lateinit var root: FrameLayout
    private lateinit var gestureHost: EdgeGestureHost
    private lateinit var webView: WebView
    private lateinit var quickPanelView: ComposeView
    private lateinit var noticeView: ComposeView

    private var endpoint: ShellEndpoint? = null
    private var documentStartScript: String? = null
    private var needsPageStartInjection = false
    private var blockedNavigations = 0

    /** 宿主状态与探活;进程本身由 [WebShellHostKeeper] 持有,这里只是观察者。 */
    private var hostStateJob: Job? = null
    private var healthJob: Job? = null
    private val health = HostHealthTracker()

    /** 切回前台时让探活立刻补一次，不用等到下一个 5s。 */
    private val probeNow = Channel<Unit>(Channel.CONFLATED)

    /** 当前顶部提示是不是探活给的；宿主恢复后只自动清掉这一条。 */
    private var probeNotice: ShellNotice? = null

    private val bootState = mutableStateOf<ShellBoot>(ShellBoot.Starting)

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var fullscreenVideo = false
    private var imeVisible = false
    private var rendererGone = false

    /** Set by the DSH page on pointerdown when the page owns the horizontal gesture. */
    @Volatile private var pageCapturesHorizontal = false

    /** The native bridge is only trusted after a loopback page has committed. */
    @Volatile private var onLoopbackPage = false

    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private var pendingMediaPermission: PermissionRequest? = null
    private var pendingMediaPlan: WebShellMediaPermission.Plan? = null
    private var panelHideJob: Job? = null

    private val uploadStaging by lazy { WebUploadStaging(File(cacheDir, "webupload")) }

    private val panelVisible = mutableStateOf(false)
    private val panelHighlight = mutableStateOf<QuickPanelAction?>(null)
    private val noticeState = mutableStateOf<ShellNotice?>(null)

    private val fileChooser = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val callback = fileChooserCallback ?: return@registerForActivityResult
        fileChooserCallback = null
        if (result.resultCode != Activity.RESULT_OK) {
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
        if (picked.isEmpty()) {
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
            runOnUiThread {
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
    }

    private val mediaPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val request = pendingMediaPermission
        val plan = pendingMediaPlan
        pendingMediaPermission = null
        pendingMediaPlan = null
        if (request == null || plan == null) return@registerForActivityResult
        if (grants.values.all { it }) request.grant(plan.resources.toTypedArray())
        else request.deny()
    }

    private val navSwipeJs = """
        (function () {
          try {
            if (!window.DeckShellNav || typeof window.DeckShellNav.swipe !== "function") return "missing";
            return window.DeckShellNav.swipe("%s");
          } catch (error) {
            return "error";
          }
        })()
    """.trimIndent()

    private val navBackJs = """
        (function () {
          try {
            if (!window.DeckShellNav || typeof window.DeckShellNav.back !== "function") return "missing";
            return window.DeckShellNav.back();
          } catch (error) {
            return "error";
          }
        })()
    """.trimIndent()

    private val shellReadyJs = """
        (function () {
          try {
            return (window.DeckShellNav && typeof window.DeckShellNav.swipe === "function") ? "1" : "0";
          } catch (error) {
            return "0";
          }
        })()
    """.trimIndent()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        liveInstances += 1
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 0x4D4B)
        }
        enableEdgeToEdge()
        // 正式入口不带 endpoint:宿主由进程级的 [WebShellHostKeeper] 持有,这里只观察状态。
        // 显式带 EXTRA_ENDPOINT 的(调试、联调页面)直接开,和以前一样。
        val provided = intent.getStringExtra(EXTRA_ENDPOINT)
        if (!provided.isNullOrBlank()) {
            openEndpoint(provided)
            return
        }
        observeHost()
        when (val state = WebShellHostKeeper.state.value) {
            is HostState.Ready -> onHostReady(state)
            HostState.Starting -> {
                bootState.value = ShellBoot.Starting
                showBootScreen()
            }
            is HostState.Failed -> onHostFailed(state)
            is HostState.Exited, HostState.Stopped -> {
                bootState.value = ShellBoot.Starting
                showBootScreen()
                WebShellHostKeeper.ensureStarted(this)
            }
        }
    }

    /** 校验 endpoint 并加载页面;不合法时整页报错,不静默打开空白页。 */
    private fun openEndpoint(raw: String?) {
        val parsed = ShellEndpoint.parse(raw)
        if (parsed == null) {
            showInvalidEndpoint(raw)
            return
        }
        startShell(parsed)
    }

    private fun startShell(parsed: ShellEndpoint) {
        endpoint = parsed
        noticeState.value = null
        buildViews()
        configureWebView(parsed)
        observeInsets()
        installBackHandler()
        webView.loadUrl(parsed.url)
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
        when (state) {
            HostState.Stopped -> Unit
            HostState.Starting -> onHostStarting()
            is HostState.Ready -> onHostReady(state)
            is HostState.Failed -> onHostFailed(state)
            is HostState.Exited -> onHostExited(state)
        }
    }

    /** 首次启动用整页；已有页面时（自动恢复）只给顶部一条轻提示，不盖掉页面。 */
    private fun onHostStarting() {
        if (::webView.isInitialized && endpoint != null) {
            noticeState.value = ShellNotice(
                message = "正在恢复连接…",
                hint = "DSH 服务刚退出，正在自动重启",
                retryLabel = "重试",
                retryAction = { retryHost() },
            )
            return
        }
        bootState.value = ShellBoot.Starting
        showBootScreen()
    }

    private fun onHostReady(state: HostState.Ready) {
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
        if (::webView.isInitialized) {
            // 自动恢复/重连：换一个新的端口和 token 直接重新加载，不重建 Activity。
            endpoint = parsed
            blockedNavigations = 0
            noticeState.value = null
            probeNotice = null
            installShellScript(parsed)
            webView.loadUrl(parsed.url)
            watchHost(parsed)
            return
        }
        startShell(parsed)
        watchHost(parsed)
    }

    /** 宿主意外退出：把退出码、存活时长和最后一行输出一起说清楚，只提示一次。 */
    private fun onHostExited(state: HostState.Exited) {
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
        bootState.value = ShellBoot.Failed(state.title, state.detail, state.hint)
        if (::webView.isInitialized && endpoint != null) {
            noticeState.value = ShellNotice(
                message = state.title,
                hint = state.detail.lineSequence().firstOrNull()?.take(120) ?: state.hint,
                retryLabel = "重试",
                retryAction = { retryHost() },
            )
            return
        }
        showBootScreen()
    }

    private fun retryHost() {
        probeNotice = null
        noticeState.value = null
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
     * 任意一次成功就清掉提示；切回前台由 [probeNow] 立刻补探一次。
     */
    private fun watchHost(parsed: ShellEndpoint) {
        healthJob?.cancel()
        health.reset()
        healthJob = lifecycleScope.launch {
            while (isActive) {
                withTimeoutOrNull(PROBE_INTERVAL_MS) { probeNow.receive() }
                if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || rendererGone) continue
                val reachable = probe(parsed)
                if (health.onProbe(reachable)) {
                    // 已有更具体的提示（宿主退出、启动失败）时不覆盖
                    if (noticeState.value != null) return@launch
                    val notice = ShellNotice(
                        message = "连接已断开",
                        hint = "DSH 服务没有响应",
                        retryLabel = "重新连接",
                        retryAction = { retryHost() },
                    )
                    probeNotice = notice
                    noticeState.value = notice
                    return@launch
                }
                if (reachable && probeNotice != null && noticeState.value === probeNotice) {
                    probeNotice = null
                    noticeState.value = null
                }
            }
        }
    }

    /** 读到状态码就算活着（401/403/5xx 都说明监听还在）；只有连不上/超时才计一次失败。 */
    private suspend fun probe(ep: ShellEndpoint): Boolean = withContext(Dispatchers.IO) {
        if (WebShellHostKeeper.current()?.exitCodeOrNull() != null) return@withContext false
        runCatching {
            val probe = java.net.URL(ep.origin + "/").openConnection() as java.net.HttpURLConnection
            probe.connectTimeout = PROBE_TIMEOUT_MS
            probe.readTimeout = PROBE_TIMEOUT_MS
            probe.instanceFollowRedirects = false
            val code = probe.responseCode
            probe.disconnect()
            code > 0
        }.getOrDefault(false)
    }

    /** 启动中/失败的整页界面;只在正式入口启动 host 时出现,不会盖住已经打开的页面。 */
    private fun showBootScreen() {
        if (::root.isInitialized) return
        setContent {
            DeckTheme(dark = appearanceDark(), reduceMotion = animationsOff(this@WebShellActivity)) {
                val colors = DeckTheme.colors
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(colors.bg)
                        .windowInsetsPadding(WindowInsets.systemBars)
                        .padding(DeckSpace.S24),
                ) {
                    val failure = bootState.value as? ShellBoot.Failed
                    Column(Modifier.fillMaxWidth().align(Alignment.CenterStart)) {
                        if (failure == null) {
                            Text("正在启动 WebShell", style = DeckType.Title, color = colors.ink)
                            Spacer(Modifier.height(DeckSpace.S12))
                            Text(
                                "正在准备运行环境并启动 DSH Web。第一次启动可能要等几十秒。",
                                style = DeckType.Body,
                                color = colors.ink2,
                            )
                        } else {
                            Text(failure.title, style = DeckType.Title, color = colors.ink)
                            Spacer(Modifier.height(DeckSpace.S12))
                            Text(failure.detail, style = DeckType.Body, color = colors.ink2)
                            Spacer(Modifier.height(DeckSpace.S8))
                            Text(failure.hint, style = DeckType.Hint, color = colors.ink3)
                            Spacer(Modifier.height(DeckSpace.S24))
                            Row {
                                TextButton(onClick = { retryHost() }) { Text("重试") }
                                TextButton(onClick = { finish() }) { Text("关闭") }
                            }
                        }
                    }
                }
            }
        }
    }

    /** 正式入口的启动状态:启动中 → 打开页面;失败停下来整页报错。 */
    private sealed interface ShellBoot {
        object Starting : ShellBoot
        class Failed(val title: String, val detail: String, val hint: String) : ShellBoot
    }

    /** endpoint 不合法时给一个能看懂的整页错误,不静默打开空白页。 */
    private fun showInvalidEndpoint(raw: String?) {
        setContent {
            DeckTheme(dark = appearanceDark(), reduceMotion = animationsOff(this@WebShellActivity)) {
                val colors = DeckTheme.colors
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(colors.bg)
                        .windowInsetsPadding(WindowInsets.systemBars)
                        .padding(DeckSpace.S24),
                ) {
                    Column(Modifier.fillMaxWidth().align(Alignment.CenterStart)) {
                        Text("无法打开 WebShell", style = DeckType.Title, color = colors.ink)
                        Spacer(Modifier.height(DeckSpace.S12))
                        Text("只支持 http://127.0.0.1:<端口> 的地址。", style = DeckType.Body, color = colors.ink2)
                        if (!raw.isNullOrBlank()) {
                            Spacer(Modifier.height(DeckSpace.S8))
                            Text(raw, style = DeckType.Hint, color = colors.ink3)
                        }
                        Spacer(Modifier.height(DeckSpace.S24))
                        TextButton(onClick = { finish() }) { Text("关闭") }
                    }
                }
            }
        }
    }

    private fun buildViews() {
        val background = ContextCompat.getColor(this, R.color.deck_bg)
        root = FrameLayout(this).apply { setBackgroundColor(background) }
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
        root.addView(gestureHost, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        quickPanelView = ComposeView(this).apply {
            visibility = View.GONE
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnLifecycleDestroyed(this@WebShellActivity))
            setContent {
                DeckTheme(dark = appearanceDark(), reduceMotion = animationsOff(this@WebShellActivity)) {
                    QuickPanel(
                        visible = panelVisible.value,
                        highlighted = panelHighlight.value,
                        onDismiss = ::dismissQuickPanel,
                        onSelect = ::onQuickPanelAction,
                    )
                }
            }
        }
        root.addView(quickPanelView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        noticeView = ComposeView(this).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnLifecycleDestroyed(this@WebShellActivity))
            setContent {
                DeckTheme(dark = appearanceDark(), reduceMotion = animationsOff(this@WebShellActivity)) {
                    ShellNoticeBar(
                        notice = noticeState.value,
                        onRetry = { noticeState.value?.retryAction?.invoke() },
                        onOpenPanel = {
                            noticeState.value = null
                            openQuickPanel()
                        },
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

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView(ep: ShellEndpoint) {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = true
            builtInZoomControls = false
            displayZoomControls = false
            setSupportZoom(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            safeBrowsingEnabled = true
        }
        if (BuildConfig.DEBUG) {
            WebView.setWebContentsDebuggingEnabled(true)
            // 只有 AOSP ATD 模拟器的 WebView 硬件合成会黑屏。以前对所有 debug 包都强制软件层,
            // 真机上等于把 3200×2136 的整页渲染压回 CPU,滑动手感会差一个数量级。
            if (needsSoftwareRenderer()) {
                webView.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            }
        }
        webView.addJavascriptInterface(DeckShellBridge(), BRIDGE_NAME)
        webView.webViewClient = ShellWebViewClient()
        webView.webChromeClient = ShellChromeClient()
        webView.setDownloadListener(DownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            startDownload(url, userAgent, contentDisposition, mimeType)
        })
        installShellScript(ep)
    }

    /** document-start 注入 deck-shell.js;WebView 不支持时退回 onPageStarted 注入。 */
    private fun installShellScript(ep: ShellEndpoint) {
        val script = runCatching {
            assets.open(SHELL_SCRIPT).bufferedReader().use { reader -> reader.readText() }
        }.getOrNull()
        if (script == null) {
            Log.e(TAG, "deck-shell.js is missing from assets")
            needsPageStartInjection = true
            return
        }
        // 端口随脚本带进去:页面只在同一个回环端口上调用桥。
        val prepared = "window.__DECK_SHELL_PORT__=" + ep.port + ";" + System.lineSeparator() + script
        documentStartScript = prepared
        val supported = runCatching {
            WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        }.getOrDefault(false)
        val installed = supported && runCatching {
            WebViewCompat.addDocumentStartJavaScript(webView, prepared, setOf(ep.origin))
        }.isSuccess
        needsPageStartInjection = !installed
        if (!installed) Log.w(TAG, "DOCUMENT_START_SCRIPT unavailable; injecting on page start")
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
                    panelVisible.value -> dismissQuickPanel()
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
        webView.evaluateJavascript(navBackJs) { result ->
            runOnUiThread {
                when (decodeNavResult(result)) {
                    "handled" -> clearNavigationNotice()
                    else -> {
                        if (decodeNavResult(result) != "none") showNavigationNotice()
                        else clearNavigationNotice()
                        pageBackFallback()
                    }
                }
            }
        }
    }

    private fun requestNavigation(direction: String) {
        if (rendererGone || !::webView.isInitialized) {
            showNavigationNotice()
            return
        }
        webView.evaluateJavascript(navSwipeJs.format(direction)) { result ->
            runOnUiThread {
                when (decodeNavResult(result)) {
                    "handled", "none" -> clearNavigationNotice()
                    else -> showNavigationNotice()
                }
            }
        }
    }

    private fun decodeNavResult(raw: String?): String =
        raw?.trim()?.removeSurrounding("\"")?.takeIf { it.isNotEmpty() } ?: "error"

    private fun clearNavigationNotice() {
        if (noticeState.value?.message == "内部导航插件未加载") noticeState.value = null
    }

    private fun showNavigationNotice() {
        noticeState.value = ShellNotice(
            "内部导航插件未加载",
            "dsh-deck-touch 没有启动；重新加载或检查 DSH profile",
            "重新加载",
            retryAction = { webView.reload() },
        )
    }

    private fun verifyNavigationPlugin(view: WebView, attempt: Int) {
        if (rendererGone) return
        view.evaluateJavascript(shellReadyJs) { value ->
            runOnUiThread {
                if (rendererGone) return@runOnUiThread
                if (value.orEmpty().contains("1")) {
                    if (noticeState.value?.message == "内部导航插件未加载") noticeState.value = null
                    return@runOnUiThread
                }
                if (attempt < 6) {
                    view.postDelayed({ verifyNavigationPlugin(view, attempt + 1) }, 700)
                } else {
                    Log.w(TAG, "page did not expose DeckShellNav")
                }
            }
        }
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
        gestureHost.setGesturesEnabled(!imeVisible && !fullscreenVideo && !panelVisible.value && !rendererGone)
    }

    private fun openQuickPanel(highlight: QuickPanelAction? = null) {
        if (rendererGone || !::quickPanelView.isInitialized) return
        panelHideJob?.cancel()
        panelHighlight.value = highlight
        panelVisible.value = true
        quickPanelView.visibility = View.VISIBLE
        updateGestureEnabled()
    }

    private fun dismissQuickPanel() {
        if (!panelVisible.value) return
        panelVisible.value = false
        panelHighlight.value = null
        panelHideJob?.cancel()
        panelHideJob = lifecycleScope.launch {
            delay(PANEL_EXIT_MS)
            if (!panelVisible.value) quickPanelView.visibility = View.GONE
        }
        updateGestureEnabled()
    }

    private fun onQuickPanelAction(action: QuickPanelAction) {
        dismissQuickPanel()
        when (action) {
            QuickPanelAction.Settings -> openSystemSettings()
            QuickPanelAction.ScheduledTasks -> emitShellAction("schedules")
            QuickPanelAction.Running -> emitShellAction("running")
            QuickPanelAction.Notifications -> emitShellAction("notifications")
        }
    }

    /** 把快捷面板的动作交给网页(web patch 监听 deck-shell:action)。 */
    private fun emitShellAction(action: String) {
        if (rendererGone || !::webView.isInitialized) return
        val js = """
            (function () {
              try {
                window.dispatchEvent(new CustomEvent("deck-shell:action", { detail: { action: "$action" } }));
                return true;
              } catch (error) {
                return false;
              }
            })()
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    private fun showSidebarNotice(message: String, hint: String) {
        // A sidebar that DSH itself has not rendered is not a user-facing error;
        // never cover the page with a top banner for it.
        Log.w(TAG, "sidebar gesture unhandled: " + message + " (" + hint + ")")
    }

    private fun showLoadNotice(message: String) {
        if (panelVisible.value) return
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
        when (uri.scheme) {
            "intent" -> {
                openIntentUri(uri.toString())
                return
            }
            "http", "https" -> {
                val extras = Bundle().apply {
                    putBinder(EXTRA_CUSTOM_TABS_SESSION, null)
                    putInt(EXTRA_CUSTOM_TABS_TOOLBAR_COLOR, ContextCompat.getColor(this@WebShellActivity, R.color.deck_bg))
                    putInt(EXTRA_CUSTOM_TABS_SHARE_STATE, CUSTOM_TABS_SHARE_STATE_ON)
                }
                val customTab = Intent(Intent.ACTION_VIEW, uri).apply {
                    addCategory(Intent.CATEGORY_BROWSABLE)
                    putExtras(extras)
                }
                if (startSafely(customTab)) return
            }
        }
        if (startSafely(Intent(Intent.ACTION_VIEW, uri))) return
        toast("没有可以打开这个链接的应用")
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

    private fun startDownload(url: String, userAgent: String?, contentDisposition: String?, mimeType: String?) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            toast("网页生成的下载链接暂不支持")
            return
        }
        val uri = runCatching { Uri.parse(url) }.getOrNull()
        if (uri == null) {
            toast("这个链接不能下载")
            return
        }
        val fileName = runCatching { URLUtil.guessFileName(url, contentDisposition, mimeType) }
            .getOrDefault("download.bin")
        val request = DownloadManager.Request(uri)
            .setTitle(fileName)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)
            .setAllowedOverMetered(true)
        mimeType?.takeIf { it.isNotBlank() }?.let { request.setMimeType(it) }
        userAgent?.takeIf { it.isNotBlank() }?.let { request.addRequestHeader("User-Agent", it) }
        CookieManager.getInstance().getCookie(url)?.takeIf { it.isNotBlank() }
            ?.let { request.addRequestHeader("Cookie", it) }
        val manager = getSystemService(DownloadManager::class.java)
        if (manager == null) {
            toast("下载服务不可用")
            return
        }
        runCatching { manager.enqueue(request) }
            .onSuccess { toast("已开始下载：" + fileName) }
            .onFailure { failure ->
                Log.w(TAG, "download failed", failure)
                toast("下载失败")
            }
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
    private fun bridgeOnShell(action: () -> Unit) {
        runOnUiThread {
            if (rendererGone || !::webView.isInitialized) return@runOnUiThread
            val ep = endpoint ?: return@runOnUiThread
            val current = webView.url ?: return@runOnUiThread
            val uri = runCatching { Uri.parse(current) }.getOrNull() ?: return@runOnUiThread
            if (ep.matches(uri)) action()
        }
    }

    /** 桥 API:只有这六个白名单方法,没有通用原生调用。 */
    private inner class DeckShellBridge {

        @JavascriptInterface
        fun openSidebar() {
            bridgeOnShell {
                showSidebarNotice("网页没有接住侧栏", "可以点「面板」用快捷面板，或重试")
            }
        }

        @JavascriptInterface
        fun closeSidebar() {
            bridgeOnShell { noticeState.value = null }
        }

        @JavascriptInterface
        fun setPreviewAutoHide(enabled: Boolean) {
            com.meixu6693.dshdeck.settings.FeatureFlags.get(this@WebShellActivity).setPreviewAutoHide(enabled)
        }

        @JavascriptInterface
        fun testPhonePreview(needsYou: Boolean) {
            if (!BuildConfig.DEBUG) return
            val bmp = android.graphics.Bitmap.createBitmap(360, 640, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bmp)
            canvas.drawColor(0xFF202020.toInt())
            val paint = android.graphics.Paint().apply { color = 0xFFFFFFFF.toInt(); textSize = 28f }
            canvas.drawText(if (needsYou) "NEEDS YOU" else "RUNNING", 24f, 80f, paint)
            PhonePreviewOverlay.show(this@WebShellActivity, bmp, needsYou, false, null)
        }

        @JavascriptInterface
        fun requestOverlayPermission() {
            bridgeOnShell {
                if (!android.provider.Settings.canDrawOverlays(this@WebShellActivity)) {
                    val intent = android.content.Intent(
                        android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        android.net.Uri.parse("package:" + packageName),
                    )
                    runCatching { startActivity(intent) }
                }
            }
        }

        @JavascriptInterface
        fun captureHorizontal(captured: Boolean) {
            // The DSH page reports a control that owns the swipe (scrubber, slider,
            // horizontal scroller). Never let a non-loopback page disable gestures.
            if (!onLoopbackPage) return
            pageCapturesHorizontal = captured
        }

        @JavascriptInterface
        fun openJobs() {
            bridgeOnShell { openQuickPanel(QuickPanelAction.Running) }
        }

        @JavascriptInterface
        fun openSystemSettings() {
            // 必须显式指到外层:不写 this@WebShellActivity 会解析成这个桥方法自身,
            // 点一次「Deck 系统设置」就无限递归 → StackOverflowError 把进程干掉。
            bridgeOnShell { this@WebShellActivity.openSystemSettings() }
        }

        @JavascriptInterface
        fun getAppSettings(): String {
            fun granted(permission: String): Boolean =
                checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED
            val notifications = if (android.os.Build.VERSION.SDK_INT >= 33) {
                granted(android.Manifest.permission.POST_NOTIFICATIONS)
            } else true
            val microphone = granted(android.Manifest.permission.RECORD_AUDIO)
            val camera = granted(android.Manifest.permission.CAMERA)
            val overlay = android.provider.Settings.canDrawOverlays(this@WebShellActivity)
            val accessibility = runCatching {
                getSystemService(android.view.accessibility.AccessibilityManager::class.java)
                    ?.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                    ?.any { it.resolveInfo?.serviceInfo?.packageName == packageName } == true
            }.getOrDefault(false)
            val version = runCatching { BuildConfig.VERSION_NAME }.getOrDefault("—")
            return "{" +
                "\"host\":{\"alive\":" + (WebShellHostKeeper.current()?.isAlive() == true) + "}," +
                "\"permissions\":{" +
                "\"microphone\":" + microphone + "," +
                "\"camera\":" + camera + "," +
                "\"notifications\":" + notifications + "," +
                "\"overlay\":" + overlay + "," +
                "\"accessibility\":" + accessibility + "," +
                "\"notificationListener\":null}," +
                "\"autoArchive\":{\"enabled\":true,\"maxSessions\":20,\"maxDays\":7}," +
                "\"pip\":true,\"teach\":true,\"previewAutoHide\":" + com.meixu6693.dshdeck.settings.FeatureFlags.get(this@WebShellActivity).previewAutoHide() + ",\"version\":\"" + version + "\"}"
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
            openExternally(uri)
            return true
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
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
            blockedNavigations = 0
            noticeState.value = null
            if (needsPageStartInjection) {
                val script = documentStartScript ?: return
                view.evaluateJavascript(script, null)
            }
        }

        override fun onPageCommitVisible(view: WebView, url: String) {
            super.onPageCommitVisible(view, url)
            val ep = endpoint ?: return
            val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return
            if (!ep.matches(uri)) return
            onLoopbackPage = true
            // 首帧画出来就能采到页面底色,不必等整页加载完;条带颜色的切换越早越不显眼。
            applyPageSurface()
        }

        override fun onPageFinished(view: WebView, url: String) {
            super.onPageFinished(view, url)
            val ep = endpoint ?: return
            val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return
            if (!ep.matches(uri)) return
            onLoopbackPage = true
            applyPageSurface()
            verifyNavigationPlugin(view, 0)
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            super.onReceivedError(view, request, error)
            if (!request.isForMainFrame) return
            showLoadNotice("页面加载失败（" + (error.description ?: error.errorCode) + "）")
        }

        override fun onReceivedHttpError(
            view: WebView,
            request: WebResourceRequest,
            errorResponse: WebResourceResponse,
        ) {
            super.onReceivedHttpError(view, request, errorResponse)
            if (!request.isForMainFrame) return
            if (errorResponse.statusCode >= 400) showLoadNotice("页面返回 HTTP " + errorResponse.statusCode)
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            rendererGone = true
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
            fileChooserCallback?.onReceiveValue(null)
            fileChooserCallback = callback
            val intent = runCatching { params.createIntent() }.getOrNull()
                ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
            if (params.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE) {
                intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
            return try {
                fileChooser.launch(intent)
                true
            } catch (failure: Exception) {
                Log.w(TAG, "file chooser failed", failure)
                fileChooserCallback = null
                callback.onReceiveValue(null)
                false
            }
        }

        override fun onPermissionRequest(request: PermissionRequest) {
            val ep = endpoint
            val uri = ep?.let { runCatching { Uri.parse(it.url) }.getOrNull() }
            if (uri == null) {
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
            if (pendingMediaPermission != null) {
                // One system permission dialog at a time; grant/deny the pending request below.
                request.deny()
                return
            }
            pendingMediaPermission = request
            pendingMediaPlan = plan
            mediaPermissionLauncher.launch(missing.toTypedArray())
        }

        override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
            if (BuildConfig.DEBUG) {
                Log.i(TAG, "console " + consoleMessage.messageLevel() + ": " + consoleMessage.message() +
                    " (" + consoleMessage.sourceId() + ":" + consoleMessage.lineNumber() + ")")
            }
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

    override fun onPause() {
        if (::webView.isInitialized) webView.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        // 回到前台立刻补一次探活：后台期间暂停，恢复后不该还挂着旧提示。
        probeNow.trySend(Unit)
        if (::webView.isInitialized) {
            webView.onResume()
            // 页面里可能刚切过深浅色,回到前台重新采一次底色。
            applyPageSurface()
        }
    }

    override fun onDestroy() {
        liveInstances = (liveInstances - 1).coerceAtLeast(0)
        pendingMediaPermission?.deny()
        pendingMediaPermission = null
        panelHideJob?.cancel()
        hostStateJob?.cancel()
        healthJob?.cancel()
        // The DSH host is process-scoped: an Activity recreation must not kill it.
        if (::webView.isInitialized) {
            webView.stopLoading()
            (webView.parent as? android.view.ViewGroup)?.removeView(webView)
            webView.destroy()
        }
        super.onDestroy()
    }

    /** 兜底条:顶部一条可见的提示 + 重试,不会静默回到旧界面。 */
    @Composable
    private fun ShellNoticeBar(
        notice: ShellNotice?,
        onRetry: () -> Unit,
        onOpenPanel: () -> Unit,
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
                    TextButton(onClick = onRetry) { Text(notice.retryLabel, style = DeckType.Label) }
                    TextButton(onClick = onOpenPanel) { Text("面板", style = DeckType.Label) }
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

    private data class ShellEndpoint(val url: String, val origin: String, val port: Int) {
        fun matches(uri: Uri): Boolean =
            uri.scheme == "http" && uri.host == "127.0.0.1" && uri.port == port

        companion object {
            fun parse(raw: String?): ShellEndpoint? {
                val text = raw?.trim().orEmpty()
                if (text.isEmpty()) return null
                val uri = runCatching { Uri.parse(text) }.getOrNull() ?: return null
                if (!uri.scheme.equals("http", ignoreCase = true)) return null
                if (uri.host != "127.0.0.1") return null
                if (uri.port !in 1..65535) return null
                if (!uri.userInfo.isNullOrEmpty()) return null
                return ShellEndpoint(text, "http://127.0.0.1:" + uri.port, uri.port)
            }
        }
    }

    companion object {
        const val EXTRA_ENDPOINT = "com.meixu6693.dshdeck.webshell.EXTRA_ENDPOINT"

        /** 本进程里活着的 WebShellActivity 数量；launcher 再入时用来避免重建整页。 */
        @Volatile var liveInstances: Int = 0
            private set

        private const val TAG = "DeckWebShell"
        private const val BRIDGE_NAME = "DeckShellBridge"
        private const val SHELL_SCRIPT = "webshell/deck-shell.js"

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

        private const val SIDEBAR_TIMEOUT_MS = 900L

        /** 探活间隔与单次超时；连续 3 次失败（约 15s）才判断开。 */
        private const val PROBE_INTERVAL_MS = 5_000L
        private const val PROBE_TIMEOUT_MS = 2_000
        private const val PANEL_EXIT_MS = 240L
        private const val EXTRA_CUSTOM_TABS_SESSION = "android.support.customtabs.extra.SESSION"
        private const val EXTRA_CUSTOM_TABS_TOOLBAR_COLOR = "android.support.customtabs.extra.TOOLBAR_COLOR"
        private const val EXTRA_CUSTOM_TABS_SHARE_STATE = "androidx.browser.customtabs.extra.SHARE_STATE"
        private const val CUSTOM_TABS_SHARE_STATE_ON = 1

        /** 正式入口:不带 endpoint,由 WebShell 自己起 DSH Web host 再加载。 */
        @JvmStatic
        fun intent(context: Context): Intent = Intent(context, WebShellActivity::class.java)

        /** 调试/联调入口:直接打开给定 endpoint,不起 host。 */
        @JvmStatic
        fun intent(context: Context, endpoint: String): Intent =
            Intent(context, WebShellActivity::class.java).putExtra(EXTRA_ENDPOINT, endpoint)
    }
}
