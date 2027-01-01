package com.meixu6693.dshdeck.remote

import android.graphics.Bitmap
import android.net.http.SslError
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.meixu6693.dshdeck.harness.DeckLog
import com.meixu6693.dshdeck.webshell.ShellPage
import com.meixu6693.dshdeck.webshell.WebEntry
import com.meixu6693.dshdeck.webshell.WebViewStartup
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Both renderers use exactly the same mount, TLS, one-use handoff and sign-in policy. */
internal class RemoteNavigation(
    url: String,
    private val official: OfficialDsh?,
    private val scope: CoroutineScope,
    entry: WebEntry,
    private val active: () -> Boolean,
    private val started: () -> Unit,
    private val login: () -> Unit,
    private val committed: () -> Unit,
    private val fail: (String) -> Unit,
    private val external: (String) -> Unit = {},
) : WebViewClient() {
    val startup = WebViewStartup(scope, entry)
    val root = official?.address?.root ?: requireNotNull(url.toHttpUrlOrNull()).also {
        require(it.isHttps && it.encodedPath == "/" && it.query == null && it.fragment == null &&
            it.username.isEmpty() && it.password.isEmpty() && it.toString() == url && it.host != "remote.deck.invalid")
    }
    val origin = official?.address?.origin ?: root.toString().removeSuffix("/")
    private val bootstrap = "$origin/__remote/session-bootstrap"
    private val redeem = "$origin/__remote/session"
    private val handoff = AtomicReference<ByteArray?>()
    private var compatibility: ShellPage.Compatibility? = null
    private var checkedNavigation = -1
    private var loginPage = false
    var navigation = 0
        private set

    fun open(view: WebView, grant: String, expiresAt: Long, ticket: String, token: String) {
        view.webViewClient = this
        compatibility = ShellPage.Compatibility(view, origin, root.toString())
        if (official != null) {
            official.prepareLogin(ticket, token)
            view.loadUrl(root.toString())
            return
        }
        require(grant.matches(Regex("[A-Za-z0-9_-]{43}")) && expiresAt > System.currentTimeMillis())
        // A native postUrl may send an opaque Origin. Use the upstream same-origin
        // POST + 303 handoff. Only the validated, single-use field enters the form.
        val form = """<!doctype html><meta name="referrer" content="same-origin">
            <meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'unsafe-inline'; form-action 'self'; base-uri 'none'">
            <form method="post" action="/__remote/session"><input type="hidden" name="browserGrant" value="$grant"></form>
            <script>document.forms[0].submit()</script>"""
        // Serve the form once at an actual HTTPS document URL so Chromium
        // attaches same-origin navigation metadata to the POST and its 303.
        handoff.set(form.toByteArray())
        view.loadUrl(bootstrap)
    }

    private fun allowed(value: String): Boolean {
        official?.let { return it.address.allows(value) }
        val target = value.toHttpUrlOrNull() ?: return false
        return target.isHttps && target.host == root.host && target.port == root.port &&
            target.username.isEmpty() && target.password.isEmpty()
    }

    private fun validSignInUrl(url: String) = url.toHttpUrlOrNull()?.let {
        it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.host != "remote.deck.invalid"
    } == true

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        if (!active()) return true
        val url = request.url.toString()
        if (allowed(url)) return false
        // During a sign-in, an external HTTPS identity provider may need to
        // navigate the top document. It gets no Deck message listeners.
        if (official != null && !official.authenticated && validSignInUrl(url)) return false
        if (request.isForMainFrame && request.hasGesture() && !request.isRedirect) {
            external(url)
        }
        return true
    }

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        val target = request.url.toString()
        if (official != null && (allowed(target) || !official.authenticated && validSignInUrl(target))) return null
        if (target == bootstrap && request.isForMainFrame && request.method == "GET") {
            handoff.getAndSet(null)?.let {
                return WebResourceResponse("text/html", "UTF-8", 200, "OK",
                    mapOf("Cache-Control" to "no-store"), ByteArrayInputStream(it))
            }
        }
        if (target != bootstrap && allowed(target)) return null
        return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden",
            emptyMap(), ByteArrayInputStream(ByteArray(0)))
    }

    override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
        if (!active()) return
        navigation++
        startup.reset(root.toString())
        loginPage = false
        if (!allowed(url) && !(official != null && !official.authenticated && validSignInUrl(url))) {
            view.stopLoading()
            fail("navigation")
            return
        }
        official?.navigating()
        started()
        compatibility?.started(view, url)
    }

    override fun onLoadResource(view: WebView, url: String) {
        if (active()) compatibility?.loading(view, url)
    }

    override fun onPageCommitVisible(view: WebView, url: String) {
        if (active()) compatibility?.applyFallback(view, url)
        if (official == null) loaded(view, url)
        else if (active() && !allowed(url)) login()
    }

    // A hidden WebView may finish navigation without a visible frame.
    // Do not confuse bootstrap, a redirect, or an HTTP error with the app.
    override fun onPageFinished(view: WebView, url: String) {
        if (active()) compatibility?.applyFallback(view, url)
        if (view.url?.substringBefore('#') == root.toString()) loaded(view, url)
        else if (official != null && active() && view.url == url) login()
    }

    private fun loaded(view: WebView, url: String) {
        if (!active() || handoff.get() != null || url.substringBefore('#') != root.toString()) return
        val site = official
        if (site == null) {
            startup.committed(view)
            committed()
            return
        }
        val index = navigation
        if (checkedNavigation == index) return
        checkedNavigation = index
        scope.launch {
            val answer = site.verify(view, loginPage)
            if (!active() || index != navigation) return@launch
            when (answer) {
                null -> {
                    site.verified(view)
                    startup.committed(view)
                    committed()
                }
                "login" -> {
                    val outcome = site.resumeLogin()
                    if (!active() || index != navigation) return@launch
                    when (outcome) {
                        null -> login()
                        "reload" -> view.loadUrl(root.toString())
                        else -> { site.problem = outcome; fail("login") }
                    }
                }
                else -> { site.problem = answer; fail("DSH check: $answer") }
            }
        }
    }

    override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
        handler.cancel()
        official?.problem = "certificate"
        fail("certificate")
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        if (request.isForMainFrame) fail("network ${error.errorCode}")
    }

    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
        if (!active()) return
        val target = request.url.toString()
        if (official != null) {
            // The official root deliberately serves its pairing page with 401.
            if (request.isForMainFrame && response.statusCode == 401 && allowed(target)) {
                loginPage = true
                return
            }
            if (!request.isForMainFrame) {
                if (official.authenticated && response.statusCode == 401 && target.startsWith(root.toString() + "api/"))
                    official.loginExpired()
                return
            }
            official.problem = when (response.statusCode) {
                403 -> "denied"
                404 -> "address"
                else -> "network"
            }
        }
        if (!request.isForMainFrame && target != redeem &&
            !(allowed(target) && response.statusCode == 401 && request.url.path?.startsWith("/api/") == true)) return
        val stage = when (target) {
            bootstrap -> "start"
            redeem -> "exchange"
            root.toString() -> "root"
            else -> if (allowed(target)) "resource" else "external"
        }
        val challenge = response.responseHeaders?.any {
            it.key.equals("cf-mitigated", true) && it.value == "challenge"
        } == true
        fail("http ${response.statusCode} stage=$stage challenge=$challenge")
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        DeckLog.event("remote renderer gone crash=${detail.didCrash()}")
        fail("renderer")
        return true
    }

    companion object {
        fun configure(view: WebView) {
            view.isSaveEnabled = false
            ShellPage.configure(view, allowContent = false)
            view.settings.apply {
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                setGeolocationEnabled(false)
            }
        }
    }
}
