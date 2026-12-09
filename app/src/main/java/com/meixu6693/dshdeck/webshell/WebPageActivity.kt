package com.meixu6693.dshdeck.webshell

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.i18n.AppLanguage
import com.meixu6693.dshdeck.i18n.tr
import com.meixu6693.dshdeck.ui.components.PageBackground
import com.meixu6693.dshdeck.ui.components.TopBar
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.animationsOff
import com.meixu6693.dshdeck.ui.theme.appearanceDark
import com.meixu6693.dshdeck.ui.theme.systemBarsFor

/**
 * App 内的网页页:DSH 页面里点到的 http(s) 链接(包括账号登录的授权页)都在这里打开,
 * 不再交给系统浏览器,所以也不会弹「选择浏览器」。
 *
 * 规则只有两条:
 * - http(s) 放行;别的 scheme 一律不执行,别让远端页面借这个页面启动任意 intent。
 * - 登录流程的终点是本机 DSH 的 /oauth/callback:这一页必须真的加载(服务端要靠它换令牌),
 *   送达后就关掉网页页回到 DSH。
 *
 * 这里没有原生桥(DeckShellBridge 只装回环的 DSH 页面),也不做网页里的文件上传。
 */
class WebPageActivity : ComponentActivity() {

    private var webView: WebView? = null
    private var shellPort = 0
    private var counted = false

    /** 回调已经发出去:再导航就是登录流程的下一步,直接关页。 */
    private var callbackSeen = false

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguage.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra(EXTRA_URL)
        val port = intent.getIntExtra(EXTRA_PORT, 0)
        if (url == null || !WebPageLinks.isWeb(url)) {
            finish()
            return
        }
        shellPort = port
        counted = true
        liveInstances += 1
        val title = mutableStateOf(hostOf(url))
        val progress = mutableIntStateOf(0)
        val loading = mutableStateOf(true)
        val view = createWebView(title, progress, loading).also { webView = it }
        setContent {
            val dark = appearanceDark()
            LaunchedEffect(dark) { systemBarsFor(dark) }
            DeckTheme(dark = dark, reduceMotion = animationsOff(this)) {
                WebPageScreen(
                    title = title.value,
                    progress = progress.intValue,
                    loading = loading.value,
                    onClose = { finish() },
                    view = view,
                )
            }
        }
        view.loadUrl(url)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val current = webView
                if (current != null && current.canGoBack()) current.goBack() else finish()
            }
        })
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val url = intent.getStringExtra(EXTRA_URL) ?: return
        if (!WebPageLinks.isWeb(url)) return
        setIntent(intent)
        shellPort = intent.getIntExtra(EXTRA_PORT, shellPort)
        callbackSeen = false
        webView?.loadUrl(url)
    }

    override fun onResume() {
        super.onResume()
        webView?.onResume()
    }

    override fun onPause() {
        webView?.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        if (counted) liveInstances -= 1
        webView?.let { view ->
            runCatching { view.stopLoading() }
            runCatching { view.webViewClient = WebViewClient() }
            runCatching { (view.parent as? ViewGroup)?.removeView(view) }
            runCatching { view.destroy() }
        }
        webView = null
        super.onDestroy()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(
        title: MutableState<String>,
        progress: MutableIntState,
        loading: MutableState<Boolean>,
    ): WebView {
        val view = WebView(this).apply {
            setBackgroundColor(ContextCompat.getColor(context, R.color.deck_bg))
            overScrollMode = View.OVER_SCROLL_NEVER
            isFocusable = true
            isFocusableInTouchMode = true
        }
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            builtInZoomControls = false
            displayZoomControls = false
            setSupportZoom(false)
            setSupportMultipleWindows(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            safeBrowsingEnabled = true
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
        view.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                runOnUiThread {
                    progress.intValue = newProgress
                    loading.value = newProgress < 100
                }
            }
        }
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val target = request.url.toString()
                if (!WebPageLinks.isWeb(target)) return true
                if (WebPageLinks.isSignInCallback(target, shellPort)) {
                    callbackSeen = true
                    return false
                }
                runOnUiThread { title.value = hostOf(target) }
                return false
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                val target = url.orEmpty()
                if (!WebPageLinks.isWeb(target)) return
                runOnUiThread { title.value = hostOf(target) }
                if (WebPageLinks.isSignInCallback(target, shellPort)) {
                    callbackSeen = true
                    return
                }
                // 登录回调已经发出去了,再跳就是完成页:不用给用户看,直接回 DSH。
                if (callbackSeen) {
                    view.stopLoading()
                    finish()
                }
            }

            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                runOnUiThread { loading.value = false }
                if (WebPageLinks.isSignInCallback(url.orEmpty(), shellPort)) finish()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                super.onReceivedError(view, request, error)
                if (request.isForMainFrame) runOnUiThread { loading.value = false }
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
                super.onReceivedHttpError(view, request, errorResponse)
                if (!request.isForMainFrame) return
                if (WebPageLinks.isSignInCallback(request.url.toString(), shellPort)) finish()
            }
        }
        view.setDownloadListener(DownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            WebDownloads.start(this, url, userAgent, contentDisposition, mimeType)
        })
        return view
    }

    companion object {
        private const val EXTRA_URL = "com.meixu6693.dshdeck.webshell.EXTRA_WEB_URL"
        private const val EXTRA_PORT = "com.meixu6693.dshdeck.webshell.EXTRA_WEB_PORT"

        /** 本进程里活着的网页页数量。 */
        @Volatile
        var liveInstances: Int = 0
            private set

        fun intent(context: Context, url: String, shellPort: Int): Intent =
            Intent(context, WebPageActivity::class.java)
                .putExtra(EXTRA_URL, url)
                .putExtra(EXTRA_PORT, shellPort)

        private fun hostOf(url: String): String {
            val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return ""
            return uri.host?.takeIf { it.isNotBlank() } ?: uri.authority.orEmpty()
        }
    }
}

@Composable
private fun WebPageScreen(
    title: String,
    progress: Int,
    loading: Boolean,
    onClose: () -> Unit,
    view: WebView,
) {
    val colors = DeckTheme.colors
    PageBackground(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            TopBar(
                title = title,
                left = DeckIcons.Close,
                onLeft = onClose,
                leftLabel = tr(R.string.cancel),
            )
            if (loading) {
                Box(Modifier.fillMaxWidth().height(2.dp).background(colors.fill)) {
                    Box(Modifier.fillMaxWidth(progress.coerceIn(0, 100) / 100f).fillMaxHeight().background(colors.accent))
                }
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())
            }
        }
    }
}