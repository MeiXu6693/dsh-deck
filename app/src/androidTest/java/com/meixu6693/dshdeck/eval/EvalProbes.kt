package com.meixu6693.dshdeck.eval

import android.hardware.display.DisplayManager
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import android.util.DisplayMetrics
import android.view.Display
import androidx.test.platform.app.InstrumentationRegistry
import com.meixu6693.dshdeck.cap.phone.a11y.AndroidScreen
import com.meixu6693.dshdeck.cap.phone.a11y.DeviceSupport
import com.meixu6693.dshdeck.core.eval.APP_CAPABILITIES
import com.meixu6693.dshdeck.core.eval.AppCapabilities
import com.meixu6693.dshdeck.core.eval.PROBE_ALLOWLIST
import com.meixu6693.dshdeck.core.screen.uistate.ActionResult
import com.meixu6693.dshdeck.cap.phone.display.AgentDisplay
import com.meixu6693.dshdeck.core.cap.web.DownloadAddressPolicy
import com.meixu6693.dshdeck.remote.RemoteKeepAliveHost
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.File

/**
 * 评测器自己对设备的只读查看:白名单探针、前置条件、任务结束后在虚拟屏上开 App 找字。
 * [sh] 以 shell 身份执行命令;[loggedIn] 是人工标记「已登录」的包名或网站列表文件，每行一个。
 */
class EvalProbes(private val sh: (String) -> String, private val loggedIn: File) {

    /** 只执行 [PROBE_ALLOWLIST] 里的命令;任务文件写不进任意命令。 */
    fun run(name: String): String {
        val cmd = PROBE_ALLOWLIST[name] ?: error("probe not in allowlist: $name")
        return sh(cmd).trim()
    }

    /**
     * 这台手机上能处理某类事的 App(见 [APP_CAPABILITIES]):按标准 Intent 查,默认处理的排在前面。
     * 命令只由能力表拼出,任务文件写不进去。没有标准 Intent 的能力返回空。
     */
    fun appCandidates(capability: String): List<String> = APP_CAPABILITIES[capability].orEmpty()
        .flatMap { i -> AppCapabilities.commands(i).flatMap { cmd -> AppCapabilities.packagesIn(runCatching { sh(cmd) }.getOrDefault("")) } }
        .distinct()

    /** 人工确认登录后将题目指定的包名或域名逐行写入 [loggedIn]，缺少记录时跳过并记录原因。 */
    fun requirementMet(req: String): Pair<Boolean, String> {
        val target = req.substringAfter(':', "")
        return when (req.substringBefore(':')) {
            "app" -> if (appCandidates(target).isNotEmpty()) true to "" else false to "这台手机上没有能处理「$target」的 App"
            "installed" -> when {
                !PACKAGE.matches(target) -> false to "前置条件写法不对：$req"
                sh("pm path $target").contains("package:") -> true to ""
                else -> false to "没装 $target"
            }
            "signedIn" -> {
                val confirmed = target.isNotBlank() && runCatching {
                    loggedIn.useLines { entries -> entries.any { it.trim() == target } }
                }.getOrDefault(false)
                if (confirmed) true to "" else false to "未登录：${target} 未在 ${loggedIn.name} 中确认"
            }
            else -> false to "不认识的前置条件：$req"
        }
    }

    /** 在一块新虚拟屏上冷启动 [pkg](或用它打开深链接),读屏直到看到 [text] 或超时。 */
    suspend fun screenHas(pkg: String, text: String, deepLink: String?): Boolean {
        require(PACKAGE.matches(pkg)) { "bad package: $pkg" }
        val shell = DeviceSupport.shell()
        val metrics = DisplayMetrics().also {
            InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(DisplayManager::class.java)
                .getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(it)
        }
        val display = AgentDisplay(shell, metrics.widthPixels, metrics.heightPixels, metrics.densityDpi, InstrumentationRegistry.getInstrumentation().targetContext.getSystemService(android.hardware.display.DisplayManager::class.java))
        try {
            val screen = AndroidScreen(DeviceSupport.service(), shell, DeviceSupport.ready(display))
            if (deepLink == null) {
                if (screen.openApp(pkg, cold = true) !is ActionResult.Ok) return false
            } else {
                // 链接只当数据传给 am,不能带引号拼出别的命令
                require('\'' !in deepLink && '\n' !in deepLink) { "bad deep link" }
                sh("am start --display ${display.displayId} -a android.intent.action.VIEW -d '$deepLink' -p $pkg")
            }
            val want = text.replace(WS, "")
            val end = System.currentTimeMillis() + SCREEN_WAIT_MS
            while (true) {
                val seen = screen.snapshot().elements.joinToString("") { it.name }.replace(WS, "")
                if (want in seen) return true
                if (System.currentTimeMillis() > end) return false
                delay(500)
            }
        } finally {
            display.release()
        }
    }

    /** 评测只读页面正文，不接入 DSH 的 WebView 桥。支持多配置时使用独立配置。 */
    suspend fun webHas(url: String, text: String): Boolean = withContext(Dispatchers.Main) {
        require(text.isNotBlank() && DownloadAddressPolicy.refusal(url) == null)
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val metrics = ctx.resources.displayMetrics
        RemoteKeepAliveHost(ctx).use { host ->
            val view = WebView(ctx)
            try {
                val cookies = if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                    val profile = ProfileStore.getInstance().getOrCreateProfile("deck-eval")
                    WebViewCompat.setProfile(view, "deck-eval")
                    profile.cookieManager
                } else CookieManager.getInstance()
                cookies.setAcceptThirdPartyCookies(view, false)
                view.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    allowFileAccess = false
                    allowContentAccess = false
                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    safeBrowsingEnabled = true
                    setGeolocationEnabled(false)
                    javaScriptCanOpenWindowsAutomatically = false
                }
                view.layout(0, 0, metrics.widthPixels, metrics.heightPixels)
                check(host.attach(view, preserveViewport = true))
                val loaded = CompletableDeferred<Boolean>()
                view.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest) =
                        DownloadAddressPolicy.refusal(request.url.toString()) != null

                    override fun shouldInterceptRequest(v: WebView, request: WebResourceRequest): WebResourceResponse? =
                        if (DownloadAddressPolicy.refusal(request.url.toString()) == null) null
                        else WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(byteArrayOf()))

                    override fun onReceivedError(v: WebView, request: WebResourceRequest, error: WebResourceError) {
                        if (request.isForMainFrame) loaded.complete(false)
                    }

                    override fun onReceivedHttpError(v: WebView, request: WebResourceRequest, error: WebResourceResponse) {
                        if (request.isForMainFrame) loaded.complete(false)
                    }

                    override fun onPageFinished(v: WebView, finished: String) {
                        if (v.url == finished) loaded.complete(DownloadAddressPolicy.refusal(finished) == null)
                    }
                }
                withTimeoutOrNull(20_000) {
                    view.loadUrl(url)
                    if (!loaded.await()) return@withTimeoutOrNull false
                    // Only the bound enters JavaScript. The expected text stays on the Kotlin side.
                    val body = CompletableDeferred<String>()
                    view.evaluateJavascript("(document.body?.innerText || '').slice(0, $WEB_TEXT_LIMIT)") {
                        body.complete(it)
                    }
                    val rendered = Json.decodeFromString<String>(body.await())
                    text.replace(WS, "") in rendered.replace(WS, "")
                } ?: false
            } finally {
                host.detach(view)
                view.stopLoading()
                view.destroy()
            }
        }
    }

    private companion object {
        const val WEB_TEXT_LIMIT = 5 * 30_000
        val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
        val WS = Regex("\\s+")
        const val SCREEN_WAIT_MS = 10_000L
    }
}
