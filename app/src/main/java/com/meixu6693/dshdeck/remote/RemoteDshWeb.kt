package com.meixu6693.dshdeck.remote

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.ByteArrayInputStream
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/**
 * One hostc handoff. The Host serves the complete DSH application. Never give this
 * renderer the packaged client's credential, network, or phone-control port.
 */
internal class RemoteDshWeb(
    private val activity: RemoteActivity,
    url: String,
    val name: String,
    val controls: Boolean,
    private val failed: (RemoteDshWeb) -> Unit,
    private val changed: (String?) -> Unit,
    private val picker: () -> Unit,
) {
    private val root = requireNotNull(url.toHttpUrlOrNull()).also {
        require(it.isHttps && it.encodedPath == "/" && it.query == null && it.fragment == null &&
            it.username.isEmpty() && it.password.isEmpty() && it.toString() == url && it.host != "remote.deck.invalid")
    }
    private val origin = root.toString().removeSuffix("/")
    private val bootstrap = "$origin/__remote/session-bootstrap"
    private val redeem = "$origin/__remote/session"
    private val profile = "deck-remote-" + UUID.randomUUID()
    val view = WebView(activity)
    val ready = CompletableDeferred<Boolean>()
    private var closed = false
    private var isolated = false
    private var broken = false
    var session: String? = null
        private set

    private fun allowed(value: String): Boolean {
        val target = value.toHttpUrlOrNull() ?: return false
        return target.isHttps && target.host == root.host && target.port == root.port &&
            target.username.isEmpty() && target.password.isEmpty()
    }

    private fun select(value: String?) {
        if (session == value) return
        session = value
        changed(value)
    }

    private fun fail() {
        if (closed || broken) return
        broken = true
        if (!ready.complete(false)) view.post { if (!closed) failed(this) }
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun open(grant: String, expiresAt: Long) {
        require(grant.matches(Regex("[A-Za-z0-9_-]{43}")) && expiresAt > System.currentTimeMillis())
        require(WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE))
        WebViewCompat.setProfile(view, profile)
        isolated = true
        WebViewCompat.getProfile(view).cookieManager.setAcceptThirdPartyCookies(view, false)
        view.isSaveEnabled = false
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            setGeolocationEnabled(false)
        }
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                closed || !allowed(request.url.toString())

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (allowed(request.url.toString())) return null
                return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden",
                    emptyMap(), ByteArrayInputStream(ByteArray(0)))
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (!allowed(url)) {
                    view.stopLoading()
                    fail()
                }
                select(null)
            }

            override fun onPageCommitVisible(view: WebView, url: String) {
                if (closed || broken || !allowed(url) || url == bootstrap || url == redeem) return
                if (ready.complete(true)) view.clearHistory()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) fail()
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                val target = request.url.toString()
                if (request.isForMainFrame || target == redeem ||
                    (allowed(target) && response.statusCode == 401 && request.url.path?.startsWith("/api/") == true)) fail()
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                fail()
                return true
            }
        }
        // The existing Deck plugin can only report the visible composer or ask to
        // display the native location chooser. Neither event confers phone access.
        WebViewCompat.addWebMessageListener(view, "DeckPreviewSessions", setOf(origin)) { source, message, from, main, _ ->
            if (!accept(source, from, main)) return@addWebMessageListener
            val raw = runCatching { message.data }.getOrNull() ?: return@addWebMessageListener
            if (raw.length > 320) return@addWebMessageListener
            val data = runCatching { JSONObject(raw) }.getOrNull() ?: return@addWebMessageListener
            val opened = data.optString("opened")
            if (opened.matches(Regex("[a-zA-Z0-9_-]{1,128}"))) select(opened)
            else if (data.optString("closed") == session) select(null)
        }
        WebViewCompat.addWebMessageListener(view, "DeckLocationPicker", setOf(origin)) { source, message, from, main, _ ->
            if (accept(source, from, main) && runCatching { message.data }.getOrNull() == "open") picker()
        }
        // A native postUrl may send an opaque Origin. Use the upstream same-origin
        // POST + 303 handoff. Only the validated, single-use field enters the form.
        val form = """<!doctype html><meta name="referrer" content="same-origin">
            <meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'unsafe-inline'; form-action 'self'; base-uri 'none'">
            <form method="post" action="/__remote/session"><input type="hidden" name="browserGrant" value="$grant"></form>
            <script>document.forms[0].submit()</script>"""
        view.loadDataWithBaseURL(bootstrap, form, "text/html", "UTF-8", bootstrap)
    }

    private fun accept(source: WebView, from: Uri, main: Boolean): Boolean =
        !closed && !broken && source === view && main && from.toString().trimEnd('/') == origin

    fun destroy() {
        if (closed) return
        closed = true
        ready.complete(false)
        select(null)
        (view.parent as? ViewGroup)?.removeView(view)
        view.destroy()
        if (isolated) runCatching { ProfileStore.getInstance().deleteProfile(profile) }
    }
}
