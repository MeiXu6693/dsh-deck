package com.meixu6693.dshdeck.webshell

import android.content.Context
import android.net.Uri
import android.webkit.DownloadListener
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebResourceRequest
import com.meixu6693.dshdeck.harness.DeckLog
import com.meixu6693.dshdeck.remote.CONTROLLER_PAGE
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.ContentDelegate.ContextElement
import org.mozilla.geckoview.GeckoSession.NavigationDelegate.LoadRequest
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.SlowScriptResponse
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebRequestError
import org.mozilla.geckoview.WebResponse

/** One view owns one session and one active document. Only the runtime is shared. */
internal class DshPage(context: Context) : GeckoView(context) {
    var webViewClient = PageClient()
    var webChromeClient: PageChrome? = null
    var url: String? = null
        private set
    var local = false
    var login = false
    var route: GeckoNavigation? = null
    var controller = false
    var profile: String? = null
    var image: String? = null
        private set
    val messages = GeckoMessages(this)
    private var controllerUrl: String? = null
    private var download: DownloadListener? = null
    private var back = false
    private var active = true
    private var closed = false
    private var pending = 0
    private var committed = false
    private var failed = false
    private var slowScriptWaits = 0

    init {
        setViewBackend(BACKEND_TEXTURE_VIEW)
        // Initialize before the first navigation, while the guest is still starting.
        BrowserEngine.extension
    }

    fun loadUrl(target: String) {
        check(!closed)
        require(if (controller) target == CONTROLLER_PAGE else Uri.parse(target).scheme in listOf("https", "http"))
        val generation = ++pending
        messages.revoke()
        BrowserEngine.extension.accept({ extension ->
            if (generation != pending || closed) return@accept
            runCatching {
                val ext = requireNotNull(extension)
                if (controller || route?.preparing == true) {
                    controllerUrl = requireNotNull(ext.metaData.baseUrl).trimEnd('/') + "/deck/controller.html"
                }
                val engine = session ?: open(ext)
                engine.loadUri(controllerUrl?.takeIf { controller || route?.preparing == true } ?: target)
            }.onFailure { unavailable(it) }
        }, { if (!closed && generation == pending) unavailable(it) })
    }

    private fun open(extension: WebExtension): GeckoSession {
        val settings = GeckoSessionSettings.Builder().contextId(profile).build()
        val engine = GeckoSession(settings)
        engine.navigationDelegate = navigation
        engine.progressDelegate = progress
        engine.contentDelegate = content
        val prompts = GeckoPermissions(this)
        engine.promptDelegate = prompts
        engine.permissionDelegate = prompts
        engine.webExtensionController.setMessageDelegate(extension, messages, "deck")
        engine.open(BrowserEngine.runtime)
        setSession(engine)
        engine.setActive(active)
        return engine
    }

    fun logicalUrl(raw: String): String? = when {
        controller -> CONTROLLER_PAGE.takeIf { raw == controllerUrl }
        raw.startsWith("http://") || raw.startsWith("https://") -> raw
        else -> null
    }

    fun prepare(port: WebExtension.Port): Boolean {
        val guard = route ?: return false
        if (!guard.preparing || port.sender.url != controllerUrl) return false
        guard.bind(port)
        return true
    }

    private fun unavailable(failure: Throwable?) {
        DeckLog.event("Gecko initialization failed ${failure?.javaClass?.simpleName}")
        gone(false)
    }

    fun evaluateJavascript(script: String, reply: ValueCallback<String>?) = messages.evaluate(script, reply)
    fun setDownloadListener(listener: DownloadListener) { download = listener }
    fun onPause() { active = false; session?.setActive(false) }
    fun onResume() { active = true; session?.setActive(true) }
    fun stopLoading() { pending++; session?.stop() }
    fun reload() { session?.reload() }
    fun clearHistory() { session?.purgeHistory() }
    fun canGoBack() = back
    fun goBack() { session?.goBack() }

    fun destroy() {
        if (closed) return
        closed = true
        messages.close()
        releaseSession()?.let { if (it.isOpen) it.close() }
        webChromeClient = null
        webViewClient = PageClient()
        download = null
    }

    private fun gone(crash: Boolean) {
        if (closed) return
        messages.revoke()
        webViewClient.onRenderProcessGone(this, object : RenderProcessGoneDetail() {
            override fun didCrash() = crash
            override fun rendererPriorityAtExit() = 0
        })
        destroy()
    }

    private val navigation = object : GeckoSession.NavigationDelegate {
        override fun onLoadRequest(session: GeckoSession, request: LoadRequest): GeckoResult<AllowOrDeny> {
            if (closed || request.target == GeckoSession.NavigationDelegate.TARGET_WINDOW_NEW) return GeckoResult.deny()
            if (controller || route?.preparing == true) return if (request.isDirectNavigation && request.uri == controllerUrl)
                GeckoResult.allow() else GeckoResult.deny()
            val block = webViewClient.shouldOverrideUrlLoading(this@DshPage, Request(request.uri, request))
            return if (block || logicalUrl(request.uri) == null) GeckoResult.deny() else GeckoResult.allow()
        }

        override fun onSubframeLoadRequest(session: GeckoSession, request: LoadRequest): GeckoResult<AllowOrDeny> {
            if (controller || closed) return GeckoResult.deny()
            if (request.uri == "about:blank") return GeckoResult.allow()
            val block = webViewClient.shouldOverrideUrlLoading(this@DshPage, Request(request.uri, request, false))
            return if (block || logicalUrl(request.uri) == null) GeckoResult.deny() else GeckoResult.allow()
        }

        override fun onLocationChange(session: GeckoSession, url: String?,
            perms: List<GeckoSession.PermissionDelegate.ContentPermission>, hasUserGesture: Boolean) {
            val next = url?.let(::logicalUrl) ?: return
            if (next.substringBefore('#') != this@DshPage.url?.substringBefore('#')) messages.revoke()
            this@DshPage.url = next
        }

        override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) { back = canGoBack }

        override fun onLoadError(session: GeckoSession, uri: String?, error: WebRequestError): GeckoResult<String>? {
            failed = true
            messages.revoke()
            webViewClient.onReceivedError(this@DshPage, Request(uri ?: url.orEmpty()), PageError(error.code))
            return null // Never override a certificate failure or expose a privileged error document.
        }
    }

    private val progress = object : GeckoSession.ProgressDelegate {
        override fun onPageStart(session: GeckoSession, url: String) {
            val next = logicalUrl(url) ?: return
            slowScriptWaits = 0
            committed = false
            failed = false
            messages.revoke()
            this@DshPage.url = next
            webViewClient.onPageStarted(this@DshPage, next, null)
        }
        override fun onProgressChange(session: GeckoSession, progress: Int) {
            webChromeClient?.onProgressChanged(this@DshPage, progress)
        }
        override fun onPageStop(session: GeckoSession, success: Boolean) {
            val current = url ?: return
            if (closed || !success || failed) return
            messages.finished = true
            commit()
            if (committed) webViewClient.onPageFinished(this@DshPage, current)
        }
    }

    fun commit() {
        val current = url ?: return
        if (closed || committed || failed || !messages.ready && !login && messages.requiresPort(current)) return
        committed = true
        webViewClient.onPageCommitVisible(this, current)
    }

    private val content = object : GeckoSession.ContentDelegate {
        // Gecko stops a slow script by default. On slow CPUs this can interrupt the DSH
        // module loader. Separate bursts can be minutes apart. Bound the number of
        // Gecko wait intervals per document, without counting time between scripts.
        override fun onSlowScript(session: GeckoSession, scriptFileName: String): GeckoResult<SlowScriptResponse>? {
            val current = url ?: return null
            if (closed || failed || controller || login || !messages.requiresPort(current)) return null
            if (slowScriptWaits >= 6) {
                failed = true
                messages.revoke()
                DeckLog.event("Gecko script timeout")
                webViewClient.onReceivedError(this@DshPage, Request(current),
                    PageError(android.webkit.WebViewClient.ERROR_TIMEOUT, "Gecko script timeout"))
                return null
            }
            slowScriptWaits++
            return GeckoResult.fromValue(SlowScriptResponse.CONTINUE)
        }

        override fun onCrash(session: GeckoSession) = gone(true)
        override fun onKill(session: GeckoSession) = gone(false)
        override fun onFirstContentfulPaint(session: GeckoSession) = commit()
        override fun onContextMenu(session: GeckoSession, x: Int, y: Int, element: ContextElement) {
            image = element.srcUri?.takeIf { element.type == ContextElement.TYPE_IMAGE } ?: return
            try { performLongClick() } finally { image = null }
        }
        override fun onExternalResponse(session: GeckoSession, response: WebResponse) {
            val headers = response.headers
            response.body?.close()
            download?.onDownloadStart(response.uri, null, headers["Content-Disposition"], headers["Content-Type"], -1)
        }
    }

    class Request(raw: String, private val source: LoadRequest? = null, private val main: Boolean = true) : WebResourceRequest {
        private val uri = Uri.parse(raw)
        override fun getUrl(): Uri = uri
        override fun isForMainFrame() = main
        override fun isRedirect() = source?.isRedirect == true
        override fun hasGesture() = source?.hasUserGesture == true
        override fun getMethod() = "GET"
        override fun getRequestHeaders() = emptyMap<String, String>()
    }
}
