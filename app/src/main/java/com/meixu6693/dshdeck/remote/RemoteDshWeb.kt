package com.meixu6693.dshdeck.remote

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.util.Log
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.meixu6693.dshdeck.webshell.EdgeGestureHost
import com.meixu6693.dshdeck.webshell.ShellPage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.ByteArrayInputStream
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/**
 * One hostc handoff. The Host serves the complete DSH application. Never give this
 * renderer the packaged client's credential, network, or phone-control port.
 */
internal class RemoteDshWeb(
    private val activity: RemoteActivity,
    url: String,
    var name: String,
    val controls: Boolean,
    private val resume: String,
    private val failed: (RemoteDshWeb) -> Unit,
    private val changed: (String?) -> Unit,
    private val picker: () -> Unit,
    private val settings: () -> Unit,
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

    companion object {
        fun supported() = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) &&
            WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
    }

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

    private var updatePort: JavaScriptReplyProxy? = null
    private var updateJob: Pair<String, CompletableDeferred<Boolean>>? = null
    val canUpdate get() = updatePort != null && updateJob == null && !closed && !broken

    fun finishUpdate() {
        updateJob?.second?.complete(true)
    }

    val updates = RemoteUpdates(activity, this)
    val deviceSettings = RemoteDeviceSettings(activity, this) { activity.activeWeb(this) }
    private var query: Pair<String, CompletableDeferred<JSONObject>>? = null
    private var webQuery: Pair<String, CompletableDeferred<JSONObject>>? = null
    private var unifiedUpdates = false

    suspend fun checkPlugin(): JSONObject {
        check(query == null && webQuery == null && !closed && !broken)
        val port = updatePort
        if (unifiedUpdates && port != null) {
            val job = UUID.randomUUID().toString() to CompletableDeferred<JSONObject>()
            webQuery = job
            try {
                val sent = runCatching {
                    port.postMessage(JSONObject().put("op", "check").put("id", job.first).toString())
                }.isSuccess
                val result = if (sent) withTimeoutOrNull(12000L) { job.second.await() } else null
                if (result?.optBoolean("ok") == true && result.has("target")) return result
            } finally {
                if (webQuery === job) webQuery = null
            }
        }
        // A hot reload can detach the plugin's web RPC. Only retry a read
        // over the same authenticated upstream connection as upgrade checks.
        check(activity.activeWeb(this))
        val job = UUID.randomUUID().toString() to CompletableDeferred<JSONObject>()
        query = job
        return try {
            activity.checkHostPlugin(job.first)
            job.second.await()
        } finally {
            if (query === job) query = null
        }
    }

    fun checked(msg: JSONObject): Boolean {
        val job = query ?: return false
        if (job.first != msg.optString("job") || !activity.activeWeb(this)) return false
        return job.second.complete(msg)
    }

    private fun resetUpdater() {
        deviceSettings.reset()
        updates.reset()
        query = null
        webQuery = null
        unifiedUpdates = false
        updatePort = null
        updateJob?.second?.complete(false)
    }

    // A reply can only acknowledge an existing request. The encrypted control
    // connection checks the installed version again before reporting success.
    suspend fun updatePlugin(installed: String, target: String): Boolean {
        if (!canUpdate) return false
        val port = updatePort ?: return false
        val id = UUID.randomUUID().toString()
        val result = CompletableDeferred<Boolean>()
        updateJob = id to result
        return try {
            port.postMessage(JSONObject().put("op", "update").put("from", installed)
                .put("target", target).put("id", id).toString())
            withTimeoutOrNull(120000L) { result.await() } == true
        } finally {
            updateJob = null
        }
    }

    private var captured = false
    val host by lazy {
        EdgeGestureHost(activity).apply {
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_YES
            view.importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_YES
            addView(view, ViewGroup.LayoutParams(-1, -1))
            horizontalCapture = { captured }
            onGestureStart = { captured = false }
            listener = EdgeGestureHost.Listener { gesture ->
                if (!closed && !broken) ShellPage.swipe(view,
                    if (gesture == EdgeGestureHost.Gesture.SwipeRight) "right" else "left") { handled ->
                    Log.i("DeckWeb", "navigation handled=$handled")
                }
            }
            ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
                setGesturesEnabled(!insets.isVisible(WindowInsetsCompat.Type.ime()))
                insets
            }
        }
    }

    fun back(fallback: () -> Unit) {
        if (broken || closed) return
        ShellPage.back(view) {
            if (!closed && !broken) {
                if (view.canGoBack()) view.goBack() else fallback()
            }
        }
    }

    private fun fail(reason: String) {
        if (closed || broken) return
        Log.w("DeckWeb", reason)
        broken = true
        if (!ready.complete(false)) view.post { if (!closed) failed(this) }
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun open(grant: String, expiresAt: Long) {
        require(grant.matches(Regex("[A-Za-z0-9_-]{43}")) && expiresAt > System.currentTimeMillis())
        require(supported())
        WebViewCompat.setProfile(view, profile)
        isolated = true
        view.isSaveEnabled = false
        ShellPage.configure(view, allowContent = false)
        view.settings.apply {
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            setGeolocationEnabled(false)
        }
        activity.files.attach(this, origin)
        activity.devicePanel.install(view, origin) { !closed && !broken && activity.ownsWeb(this) }
        // A native postUrl may send an opaque Origin. Use the upstream same-origin
        // POST + 303 handoff. Only the validated, single-use field enters the form.
        val form = """<!doctype html><meta name="referrer" content="same-origin">
            <meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'unsafe-inline'; form-action 'self'; base-uri 'none'">
            <form method="post" action="/__remote/session"><input type="hidden" name="browserGrant" value="$grant"></form>
            <script>document.forms[0].submit()</script>"""
        // Serve the form once at an actual HTTPS document URL so Chromium
        // attaches same-origin navigation metadata to the POST and its 303.
        val handoff = java.util.concurrent.atomic.AtomicReference(form.toByteArray())
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (closed || broken) return true
                val url = request.url.toString()
                if (allowed(url)) return false
                if (request.isForMainFrame && request.hasGesture() && !request.isRedirect) {
                    activity.files.external(this@RemoteDshWeb, url)
                }
                return true
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val target = request.url.toString()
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
                if (!allowed(url)) {
                    view.stopLoading()
                    fail("navigation")
                }
                activity.devicePanel.revoke(view)
                activity.files.cancel(this@RemoteDshWeb)
                resetUpdater()
                select(null)
            }

            override fun onPageCommitVisible(view: WebView, url: String) = loaded(view, url)

            // A hidden WebView may finish navigation without a visible frame.
            // Do not confuse bootstrap, a redirect, or an HTTP error with the app.
            override fun onPageFinished(view: WebView, url: String) {
                if (view.url?.substringBefore('#') == root.toString()) loaded(view, url)
            }

            private fun loaded(view: WebView, url: String) {
                if (closed || broken || handoff.get() != null || url.substringBefore('#') != root.toString()) return
                if (ready.complete(true)) {
                    view.clearHistory()
                    view.requestFocus()
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) fail("network ${error.errorCode}")
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (closed || broken) return
                val target = request.url.toString()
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
                fail("renderer")
                return true
            }
        }
        WebViewCompat.addWebMessageListener(view, "DeckPageGesture", setOf(origin)) { source, message, from, main, _ ->
            if (accept(source, from, main)) captured = runCatching { message.data }.getOrNull() == "capture"
        }
        // Device switches belong to user input in this document. Keep the posting
        // capability inside the document-start closure, out of the page API.
        val switchKey = UUID.randomUUID().toString()
        WebViewCompat.addWebMessageListener(view, "DeckDeviceSettings", setOf(origin)) { source, message, from, main, reply ->
            if (!accept(source, from, main)) return@addWebMessageListener
            val command = runCatching { message.data }.getOrNull() ?: return@addWebMessageListener
            if (command.startsWith(switchKey) && command.length <= switchKey.length + 24) {
                deviceSettings.changeSwitch(command.removePrefix(switchKey), reply)
            } else if (command.length <= 32) deviceSettings.receive(command, reply)
        }
        val script = """
            if (window === window.top && window.DeckPageGesture) {
                const port = window.DeckDeviceSettings;
                const sendSwitch = port.postMessage.bind(port);
                const now = performance.now.bind(performance);
                const closest = Function.prototype.call.bind(Element.prototype.closest);
                const attr = Function.prototype.call.bind(Element.prototype.getAttribute);
                let selected = '', at = -Infinity;
                window.addEventListener('click', e => {
                    if (!e.isTrusted || !(e.target instanceof Element)) return;
                    const row = closest(e.target, '[data-deck-setting]');
                    selected = row && attr(row, 'data-deck-setting');
                    at = now();
                }, true);
                const deviceAction = key => {
                    if (now() - at > 5000) return false;
                    at = -Infinity;
                    selected = '';
                    sendSwitch('${switchKey}' + key);
                    return true;
                };
                const changeSwitch = key => key === selected && deviceAction(key);
                let state = '{"runtimeAvailable":false}';
                port.onmessage = event => {
                    state = event.data;
                    window.dispatchEvent(new Event('deck-permissions-changed'));
                };
                let resume = ${JSONObject.quote(resume.takeIf { it.matches(Regex("[a-zA-Z0-9_-]{1,128}")) }.orEmpty())};
                const expires = Date.now() + 15000;
                const discard = () => { resume = ''; };
                window.addEventListener('pointerdown', discard, { once: true, capture: true });
                window.addEventListener('keydown', discard, { once: true, capture: true });
                window.DeckShellBridge = Object.freeze({
                    takeResumeSession: () => {
                        const id = Date.now() < expires ? resume : '';
                        discard();
                        return id;
                    },
                    checkDeckUpdates: () => { port.postMessage('checkUpdates'); return true; },
                    downloadDeckUpdate: key => {
                        if (!['plugin','apk','all'].includes(key)) return false;
                        return deviceAction('update:' + key);
                    },
                    refreshPhoneStatus: () => port.postMessage('phoneStatus'),
                    setOperationScreen: value => {
                        if (value !== 'main' && value !== 'secondary') return false;
                        return deviceAction(value);
                    },
                    setAndroidTerminal: mode => {
                        return ['off','helper','root'].includes(mode) && changeSwitch('terminal:' + mode);
                    },
                    setPhoneSource: (key, on) => {
                        if (!['wireless','shizuku','root'].includes(key) || typeof on !== 'boolean') return {ok:false};
                        return {ok:changeSwitch(key + (on ? ':on' : ':off'))};
                    },
                    requestOperationScreen: value => {
                        if (value === 'main' || value === 'secondary') deviceAction(value);
                    },
                    captureHorizontal: owned => DeckPageGesture.postMessage(owned ? 'capture' : 'release'),
                    getDeviceSettings: () => state,
                    openPermissionTarget: key => {
                        const groups = JSON.parse(state).permissionGroups || [];
                        return groups.some(group => group.rows.some(row => row.key === key)) && deviceAction(key);
                    },
                    openDeviceDirectories: () => deviceAction('directories'),
                    openSystemSettings: () => deviceAction('details'),
                    setPreviewAutoHide: on => deviceAction(on ? 'preview:on' : 'preview:off'),
                    setVolumeKeyDarkScreen: on => deviceAction(on ? 'volume:on' : 'volume:off')
                });
                port.postMessage('read');
            }
            ${ShellPage.installer(activity)}(${JSONObject.quote(origin)}, "");
        """.trimIndent()
        WebViewCompat.addDocumentStartJavaScript(view, script, setOf(origin))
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
        WebViewCompat.addWebMessageListener(view, "DeckRemoteSettings", setOf(origin)) { source, message, from, main, reply ->
            if (!accept(source, from, main)) return@addWebMessageListener
            val raw = runCatching { message.data }.getOrNull() ?: return@addWebMessageListener
            when (raw) {
                "open" -> settings()
                "web-offline" -> if (reply === updatePort && ready.isCompleted) fail("DSH connection lost")
                "update-ready" -> updatePort = reply
                "updates-ready" -> { updatePort = reply; unifiedUpdates = true }
                else -> {
                    if (raw.length > 384) return@addWebMessageListener
                    val data = runCatching { JSONObject(raw) }.getOrNull() ?: return@addWebMessageListener
                    val id = data.optString("id")
                    webQuery?.takeIf { it.first == id }?.second?.complete(data)
                    updateJob?.takeIf { it.first == id && !it.second.isCompleted }?.let { job ->
                        val ok = data.optBoolean("ok")
                        if (!ok) updates.webFailure(data.optString("reason"))
                        job.second.complete(ok)
                    }
                }
            }
        }
        view.loadUrl(bootstrap)
    }

    private fun accept(source: WebView, from: Uri, main: Boolean): Boolean =
        !closed && !broken && source === view && main && from.toString().trimEnd('/') == origin

    fun destroy() {
        if (closed) return
        closed = true
        activity.devicePanel.detach(view)
        activity.files.cancel(this)
        resetUpdater()
        ready.complete(false)
        select(null)
        (view.parent as? ViewGroup)?.removeView(view)
        view.destroy()
        if (isolated) runCatching { ProfileStore.getInstance().deleteProfile(profile) }
    }
}
