package com.meixu6693.dshdeck.remote

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * The site owns the browser session. The controller gets typed plugin results,
 * never cookies, arbitrary HTTP access or an endpoint chosen by the Web page.
 */
internal class OfficialDsh(
    val address: OfficialAddress, val binding: String, private val fresh: Boolean, private val dev: Boolean,
    private val keepHost: RemoteKeepAliveHost?, private val browserOnly: Boolean = false,
) {
    private class Reply(val source: Any, val postMessage: (String) -> Unit)
    private val root = address.root
    private val bridgePage = root.newBuilder().addPathSegment("__deck_keepalive__").build().toString()
    private var document: Reply? = null
    private var loginPort: RemotePort? = null
    private var bridgeView: WebView? = null
    private var bridgePort: Reply? = null
    private var bridgeContext: Context? = null
    private var siteView: WebView? = null
    private var cookies: CookieManager? = null
    private var background = false
    private var bridgeFailures = 0
    private var bridgeNextAttemptAt = 0L
    private var bridgeTimeout: Runnable? = null
    private val bridgeRequests = mutableSetOf<String>()
    private val main = Handler(Looper.getMainLooper())
    private var opening: CompletableDeferred<Boolean>? = null
    private val requests = mutableMapOf<String, CompletableDeferred<JSONObject>>()
    private var loginForm = false
    private var closed = false
    private var saved = !fresh
    @Volatile var authenticated = false
        private set
    var waiting = false
        private set
    var problem = "network"
    private var pending: Pair<String, String>? = null

    // Keep the site's own network path and cookies. A Web document can only
    // answer a pending call. It cannot grant itself access to a phone or address.
    fun attach(view: WebView) {
        check(!browserOnly)
        WebViewCompat.addWebMessageListener(view, "DeckSiteReply", setOf(address.origin)) { source, msg, origin, main, reply ->
            if (closed || !main || source !== view || origin.toString().trimEnd('/') != address.origin ||
                view.url?.substringBefore('#') != root.toString()) return@addWebMessageListener
            val raw = runCatching { msg.data }.getOrNull() ?: return@addWebMessageListener
            receive(raw, reply, reply::postMessage)
        }
    }

    private fun receive(raw: String, source: Any, send: (String) -> Unit) {
        if (raw == "login" || raw == "page") {
            val ready = opening ?: return
            if (!ready.isCompleted) {
                document = Reply(source, send)
                loginForm = raw == "login"
                ready.complete(true)
            }
            return
        }
        if (source !== document?.source || raw.length > MAX_REPLY) return
        val result = runCatching { JSONObject(raw) }.getOrNull() ?: return
        requests[result.optString("id")]?.complete(result)
    }

    /** Same fetch bridge for the signed-in page and the background private-display page. */
    private fun bridgeScript(hello: String, requirePageUrl: Boolean): String {
        val source = if (browserOnly) "event.ports[0]" else "window.DeckSiteReply"
        val topGuard = if (requirePageUrl) "window !== window.top || location.href.split('#')[0] !== base"
            else "window !== window.top"
        val handlerGuard = if (requirePageUrl) "location.href.split('#')[0] !== base || lifetime.signal.aborted"
            else "lifetime.signal.aborted"
        return """
            (() => {
              const base = ${JSONObject.quote(root.toString())};
              if ($topGuard) return;
              const port = $source;
              const send = port.postMessage.bind(port);
              const request = window.fetch.bind(window);
              const lifetime = new AbortController();
              window.addEventListener('pagehide', () => lifetime.abort(), { once: true });
              port.onmessage = async event => {
                if ($handlerGuard) return;
                const { id, path, body, timeout } = JSON.parse(event.data);
                const abort = new AbortController();
                const cancel = () => abort.abort();
                const timer = setTimeout(cancel, timeout);
                lifetime.signal.addEventListener('abort', cancel, { once: true });
                try {
                  const token = path.startsWith('?token=');
                  const qr = path === '?login=qr';
                  const api = path.startsWith('api/');
                  const init = { method: token ? 'GET' : 'POST', mode: 'same-origin',
                    credentials: 'same-origin', cache: 'no-store', referrerPolicy: 'no-referrer',
                    redirect: token ? 'follow' : api ? 'manual' : 'error', signal: abort.signal };
                  if (!token) {
                    init.headers = { 'Content-Type': qr ? 'text/plain' : 'application/json' };
                    init.body = qr ? body : JSON.stringify(body);
                  }
                  const response = await request(base + path, init);
                  // A forward-auth redirect is opaque to fetch. Never forward the
                  // API body to the login service or retry the original action.
                  const redirected = api && response.type === 'opaqueredirect';
                  const result = { id, status: redirected ? 401 : response.status };
                  if (!token && !qr && response.status === 200 &&
                      response.headers.get('content-type')?.split(';')[0].trim() === 'application/json') {
                    const text = await response.text();
                    if (text.length > $MAX_REPLY) throw Error();
                    result.reply = JSON.parse(text);
                    if (path === 'api/session/list' && result.reply?.result?.ok === true) {
                      const items = result.reply.result.value?.items;
                      if (!Array.isArray(items) || !items.every(item => typeof item?.running === 'boolean')) throw Error();
                      // Only the aggregate crosses into the shell, never titles, paths or history.
                      result.reply.result.value = { running: items.some(item => item.running) };
                    }
                  }
                  const data = JSON.stringify(result);
                  send(data.length <= $MAX_REPLY ? data : JSON.stringify({ id, status: 413 }));
                } catch {
                  if (!lifetime.signal.aborted) send(JSON.stringify({ id, status: 0 }));
                } finally {
                  clearTimeout(timer);
                  lifetime.signal.removeEventListener('abort', cancel);
                }
              };
              $hello
            })()
        """.trimIndent()
    }

    // The temporary browser needs just the fixed sign-in exchange and status check.
    // Install nothing in redirects, frames or other paths on this origin.
    private fun bindLoginPort(view: WebView, ready: CompletableDeferred<Boolean>, script: String) {
        // Browser-generated postMessage events from child frames are trusted too.
        // Bind only the framework transfer prepared for this document.
        val offer = UUID.randomUUID().toString()
        val listener = """
            (() => {
              if (window !== window.top || location.href.split('#')[0] !== ${JSONObject.quote(root.toString())}) return false;
              window.addEventListener('message', function connect(event) {
                if (!event.isTrusted || event.data !== ${JSONObject.quote(offer)} || event.ports.length !== 1) return;
                window.removeEventListener('message', connect);
                $script
              });
              return true;
            })()
        """.trimIndent()
        view.evaluateJavascript(listener) { installed ->
            if (closed || opening !== ready || ready.isCompleted) return@evaluateJavascript
            if (installed != "true" || view.url?.substringBefore('#') != root.toString()) {
                ready.complete(false)
                return@evaluateJavascript
            }
            lateinit var port: RemotePort
            port = RemotePort(view, root.toString(), MAX_REPLY) {
                if (!closed && loginPort === port) receive(it, port, port::send)
            }
            loginPort = port
            runCatching { port.connect(address.origin, offer) }.onFailure { ready.complete(false) }
        }
    }

    private suspend fun bind(view: WebView): Boolean {
        val ready = CompletableDeferred<Boolean>()
        opening = ready
        try {
            // This script runs at the clean mount only. No credentials are interpolated.
            val script = bridgeScript(
                hello = "send(document.querySelector('dsh-device-pairing, #token-form, #qr-notice') ? 'login' : 'page');",
                requirePageUrl = true,
            )
            if (browserOnly) bindLoginPort(view, ready, script) else view.evaluateJavascript(script, null)
            return withTimeoutOrNull(5000L) { ready.await() } == true
        } finally {
            if (opening === ready) opening = null
        }
    }

    // The foreground page can be hidden while Deck is in the background. Keep a
    // second page on the private display, using the same WebView profile so the
    // host session's cookie stays inside the signed-in site. The page has no UI
    // and only answers native, already-authorized official requests.
    @SuppressLint("SetJavaScriptEnabled")
    private fun startBridge() {
        if (closed || !authenticated || bridgeView != null) return
        if (SystemClock.elapsedRealtime() < bridgeNextAttemptAt) return
        val host = keepHost ?: return
        val context = bridgeContext ?: return
        val view = runCatching { WebView(context) }.getOrNull() ?: return
        if (!runCatching { WebViewCompat.setProfile(view, address.profile) }.isSuccess) {
            runCatching { view.destroy() }
            recordBridgeFailure()
            return
        }
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
            cacheMode = WebSettings.LOAD_NO_CACHE
        }
        view.isSaveEnabled = false
        view.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url.toString()
                if (url == bridgePage) return WebResourceResponse(
                    "text/html", "utf-8", 200, "OK",
                    mapOf(
                        "Cache-Control" to "no-store",
                        "Content-Security-Policy" to
                            "default-src 'none'; script-src 'unsafe-inline'; connect-src 'self'",
                    ),
                    ByteArrayInputStream(BRIDGE_HTML.toByteArray(Charsets.UTF_8)),
                )
                return if (url.startsWith(root.toString() + "api/")) null
                    else WebResourceResponse(
                        "text/plain", "utf-8", 403, "Forbidden", emptyMap(),
                        ByteArrayInputStream(ByteArray(0)),
                    )
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

            override fun onPageFinished(view: WebView, url: String?) {
                if (closed || view !== bridgeView || bridgePort != null) return
                if (view.url != bridgePage) {
                    bridgeFailed(view)
                    return
                }
                view.evaluateJavascript(
                    bridgeScript("send('page');", requirePageUrl = false), null,
                )
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame && view === bridgeView) bridgeFailed(view)
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (view === bridgeView) bridgeFailed(view)
                return true
            }
        }
        WebViewCompat.addWebMessageListener(
            view, "DeckSiteReply", setOf(address.origin),
        ) { source, msg, from, main, reply ->
            if (closed || !main || source !== view || from.toString().trimEnd('/') != address.origin) {
                return@addWebMessageListener
            }
            val raw = runCatching { msg.data }.getOrNull() ?: return@addWebMessageListener
            if (raw == "page") {
                if (bridgeView === view && view.url == bridgePage) {
                    bridgePort = Reply(reply, reply::postMessage)
                    clearBridgeTimeout()
                }
                return@addWebMessageListener
            }
            if (bridgeView !== view || reply !== bridgePort?.source || raw.length > MAX_REPLY) {
                return@addWebMessageListener
            }
            val result = runCatching { JSONObject(raw) }.getOrNull() ?: return@addWebMessageListener
            requests[result.optString("id")]?.complete(result)
        }
        if (!host.attach(view)) {
            runCatching { view.destroy() }
            recordBridgeFailure()
            return
        }
        bridgeView = view
        if (runCatching { view.loadUrl(bridgePage) }.isFailure) {
            bridgeFailed(view)
            return
        }
        armBridgeTimeout(view)
    }

    private fun recordBridgeFailure() {
        bridgeFailures = (bridgeFailures + 1).coerceAtMost(8)
        val shift = (bridgeFailures - 1).coerceIn(0, 5)
        bridgeNextAttemptAt = SystemClock.elapsedRealtime() +
            minOf(BRIDGE_RETRY_MAX_MS, BRIDGE_RETRY_BASE_MS shl shift)
    }

    private fun resetBridgeFailures() {
        bridgeFailures = 0
        bridgeNextAttemptAt = 0L
    }

    private fun bridgeFailed(view: WebView) {
        if (view !== bridgeView) return
        recordBridgeFailure()
        Log.w("DeckRemote", "official background bridge failed (attempt $bridgeFailures)")
        stopBridge()
    }

    private fun armBridgeTimeout(view: WebView) {
        clearBridgeTimeout()
        val timeout = Runnable {
            bridgeTimeout = null
            if (bridgeView === view && bridgePort == null) bridgeFailed(view)
        }
        bridgeTimeout = timeout
        main.postDelayed(timeout, BRIDGE_TIMEOUT_MS)
    }

    private fun clearBridgeTimeout() {
        bridgeTimeout?.let { main.removeCallbacks(it) }
        bridgeTimeout = null
    }

    private fun stopBridge() {
        clearBridgeTimeout()
        val view = bridgeView
        bridgeView = null
        bridgePort = null
        val waiting = bridgeRequests.toList()
        bridgeRequests.clear()
        for (id in waiting) requests.remove(id)?.complete(JSONObject().put("status", 0))
        if (view == null) return
        keepHost?.detach(view)
        runCatching { (view.parent as? ViewGroup)?.removeView(view) }
        runCatching { view.destroy() }
    }

    fun setBackground(value: Boolean) {
        background = value
        if (value && bridgeView == null) startBridge()
    }

    private suspend fun awaitBridge(maxWaitMs: Long): Reply? {
        if (bridgePort == null && bridgeView != null) {
            withTimeoutOrNull(maxWaitMs) {
                while (bridgePort == null && bridgeView != null) delay(25)
            }
        }
        return bridgePort
    }

    private suspend fun bridgeFor(path: String): Reply? {
        // The phone read is a long poll. Keep it on the always-running bridge even
        // in foreground so entering background cannot strand it on the hidden page.
        // Other foreground requests stay on the real page and only move to the
        // bridge when the Activity is no longer visible.
        val independent = path == PHONE_PATH || path == "api/session/list"
        if (!background && !independent) return null
        if (bridgeView == null) startBridge()
        return awaitBridge(if (background) BRIDGE_READY_WAIT_MS else BRIDGE_WAIT_MS)
    }

    private suspend fun request(
        path: String, body: Any?, timeout: Long, direct: Boolean = false,
    ): JSONObject {
        val useBridge = !direct && keepHost != null
        val bridge = if (useBridge) bridgeFor(path) else null
        if (background && useBridge && bridge == null) throw IOException()
        val port = bridge ?: document ?: throw IOException()
        val fromBridge = bridge != null && port === bridge
        val id = UUID.randomUUID().toString()
        val pending = CompletableDeferred<JSONObject>()
        val request = JSONObject().put("id", id).put("path", path).put("body", body).put("timeout", timeout * 1000)
        requests[id] = pending
        if (fromBridge) bridgeRequests += id
        try {
            val posted = runCatching { port.postMessage(request.toString()) }
            if (posted.isFailure) {
                if (fromBridge) {
                    recordBridgeFailure()
                    stopBridge()
                }
                throw IOException(posted.exceptionOrNull())
            }
            val result = withTimeoutOrNull(timeout * 1000 + 1000) { pending.await() }
            if (result == null) {
                if (fromBridge) {
                    recordBridgeFailure()
                    stopBridge()
                }
                throw IOException()
            }
            val current = if (fromBridge) bridgePort else document
            if (result.optInt("status") == 0 || port !== current) throw IOException()
            if (fromBridge) resetBridgeFailures()
            if (path.startsWith("api/") && result.optInt("status") == 401) loginExpired()
            return result
        } finally {
            requests.remove(id)
            bridgeRequests.remove(id)
        }
    }

    // Always navigate to the clean mount first. A forward-auth provider
    // receives that URL, never a login code in the return address. Only
    // redeem a code once the mount has served DSH's sign-in page.
    // Verification and login exchange always use the real page, even in background;
    // the bridge requires an authenticated page and cannot bootstrap itself.
    fun prepareLogin(ticket: String, token: String) {
        if (ticket.isEmpty() && token.isEmpty()) return
        require(ticket.isEmpty() != token.isEmpty() && (ticket + token).matches(Regex("[A-Za-z0-9_-]{43}")))
        pending = ticket to token
    }

    suspend fun resumeLogin(): String? {
        if (!loginForm) return null
        val (ticket, token) = pending ?: return null
        pending = null
        val qr = ticket.isNotEmpty()
        val code = try {
            val response = if (qr) request("?login=qr", ticket, 20, direct = true)
                else request("?token=$token", null, 20, direct = true)
            response.getInt("status")
        } catch (_: Exception) { return "network" }
        if (code == (if (qr) 204 else 200)) return "reload"
        return when (code) {
            401, 410 -> "used"
            403 -> "denied"
            in 500..599 -> "network"
            else -> "address"
        }
    }

    fun loginExpired() {
        if (closed || !authenticated) return
        authenticated = false
        val view = siteView ?: return
        val previous = document ?: return
        // Only the initial clean GET may follow the site's sign-in flow.
        // Coalesce concurrent failures and leave a newer navigation alone.
        main.post {
            if (!closed && !authenticated && siteView === view && document === previous)
                view.loadUrl(root.toString())
        }
    }

    fun navigating() {
        authenticated = false
        loginPort?.close()
        loginPort = null
        document = null
        loginForm = false
        opening?.complete(false)
        requests.values.toList().forEach { it.complete(JSONObject()) }
        stopBridge()
    }

    fun needsLogin() { waiting = true }

    suspend fun verify(view: WebView, unauthorized: Boolean): String? {
        val response = try {
            if (!bind(view)) return "network"
            if (loginForm || unauthorized) return "login"
            rpc("remoteConnection/status", JSONObject().put("id", JSONObject.NULL), direct = true)
        } catch (_: IOException) { return "network" }
        catch (_: Exception) { return "address" }
        return when (response.optInt("status")) {
            200 -> if (response.optJSONObject("value")?.optBoolean("ok") == true) null else "address"
            401 -> "login"
            403 -> "denied"
            in 500..599 -> "network"
            else -> "address"
        }
    }

    fun verified(view: WebView) {
        pending = null
        authenticated = true
        waiting = false
        saved = true
        siteView = view
        // The private browser owns its process's data directory. The integrated
        // view uses a named profile. Never copy cookies between them.
        cookies = if (browserOnly) CookieManager.getInstance() else WebViewCompat.getProfile(view).cookieManager
        cookies?.flush()
        if (browserOnly) {
            loginPort?.close()
            loginPort = null
            return
        }
        bridgeContext = view.context.applicationContext
        resetBridgeFailures()
        startBridge()
    }

    fun destroy() {
        closed = true
        pending = null
        navigating()
        bridgeContext = null
        siteView = null
        // Include renewals and sign-outs after verification, especially before
        // the private browser process exits.
        cookies?.flush()
        cookies = null
        if (!saved && !browserOnly) runCatching { clearProfile(address.id) }
    }

    private suspend fun rpc(
        method: String, args: JSONObject, timeout: Long = 16, direct: Boolean = false,
    ): JSONObject {
        val id = UUID.randomUUID().toString()
        val message = JSONObject().put("type", "client-request").put("rpcId", id)
            .put("method", method).put("payload", JSONObject().put("args", args))
        val response = request("api/$method", message, timeout, direct)
        val reply = response.remove("reply") as? JSONObject ?: return response
        require(reply.getString("type") == "server-response" && reply.getString("rpcId") == id)
        return response.put("value", reply.getJSONObject("result"))
    }

    /** Fixed read-only status check. Not part of the controller's generic dispatch API. */
    suspend fun hasRunningSessions(): Boolean? {
        if (closed || !authenticated) return null
        val result = rpc("session/list", JSONObject(), timeout = 8)
        if (closed || !authenticated || result.optInt("status") != 200) return null
        val reply = result.optJSONObject("value") ?: return null
        if (reply.opt("ok") != true) return null
        return reply.optJSONObject("value")?.opt("running") as? Boolean
    }

    suspend fun dispatch(msg: JSONObject): JSONObject {
        require(!browserOnly && authenticated && binding == msg.getString("binding"))
        val method = msg.getString("method")
        val args = msg.getJSONObject("args")
        if (method == "phone") {
            val handle = msg.getString("handle")
            require(handle.matches(Regex("[a-f0-9-]{36}")))
            val op = args.getString("op")
            require(op in setOf("probe", "open", "read", "write", "close"))
            val frame = JSONObject().put("op", op).put("handle", handle)
            if (op == "write") {
                val data = args.getString("data")
                require(data.length <= 256 * 1024)
                frame.put("data", data).put("more", args.getBoolean("more"))
            }
            val result = request(PHONE_PATH, frame, if (op == "read") 30 else 16)
            val reply = result.remove("reply") as? JSONObject
            if (reply == null && result.optInt("status") == 200) result.put("status", 404)
            return result.put("value", reply?.optString("data"))
        }
        val spec = if (dev) "$BUNDLE@dev" else BUNDLE
        val params = JSONObject()
        when (method) {
            "listBundles" -> params.put("options", JSONObject().put("names", JSONArray().put(BUNDLE)))
            "listVersions" -> params.put("name", BUNDLE)
            "inspect" -> params.put("spec", spec)
            "installBundle" -> params.put("spec", spec).put("options", JSONObject().put("enabled", true)
                .put("requestId", UUID.randomUUID().toString()))
            "setBundleEnabled" -> params.put("name", BUNDLE).put("enabled", true)
            "updateBundle" -> {
                val version = args.getString("version")
                require(version.matches(Regex("""\d+\.\d+\.\d+(-dev\.\d+)?""")) && version.length <= 64)
                params.put("name", BUNDLE).put("version", version)
            }
            else -> error("Unsupported DSH method")
        }
        return rpc("pluginManager/$method", params, if (method in setOf("installBundle", "updateBundle")) 125 else 20)
    }

    companion object {
        private const val MAX_REPLY = 4 * 1024 * 1024
        private const val BUNDLE = "dsh-deck-bridge"
        private const val PHONE_PATH = "api/$BUNDLE/phone"
        private const val BRIDGE_HTML = "<!doctype html><meta charset=\"utf-8\">"
        private const val BRIDGE_TIMEOUT_MS = 5_000L
        private const val BRIDGE_WAIT_MS = 1_500L
        private const val BRIDGE_READY_WAIT_MS = 6_000L
        private const val BRIDGE_RETRY_BASE_MS = 1_000L
        private const val BRIDGE_RETRY_MAX_MS = 30_000L
        // Some WebView versions keep a Profile loaded for the lifetime
        // of the app. Clear its Web data explicitly if deletion is refused.
        private fun clearProfile(id: String): CompletableDeferred<Unit> {
            val name = OfficialAddress.profileFor(id)
            val profiles = ProfileStore.getInstance()
            val done = CompletableDeferred<Unit>()
            try {
                profiles.deleteProfile(name)
                done.complete(Unit)
            } catch (_: IllegalStateException) {
                val profile = profiles.getProfile(name) ?: return done.apply { complete(Unit) }
                profile.webStorage.deleteAllData()
                profile.cookieManager.removeAllCookies { done.complete(Unit) }
            }
            return done
        }

        suspend fun forget(id: String) = clearProfile(id).await()
    }
}
