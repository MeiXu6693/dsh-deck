package com.meixu6693.dshdeck.remote

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.http.SslError
import android.webkit.SslErrorHandler
import android.content.MutableContextWrapper
import com.meixu6693.dshdeck.harness.DeckLog
import com.meixu6693.dshdeck.webshell.DeckDevicePanel
import com.meixu6693.dshdeck.webshell.PhonePreviewPopup
import com.meixu6693.dshdeck.capsule.WebApprovals
import com.meixu6693.dshdeck.task.WebPhoneTurns
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import android.net.Uri
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.util.Log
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
 * A Remote handoff or an official Web mount serves the same complete DSH application. Never give this
 * renderer the packaged client's credential, network, or phone-control port.
 */
internal class RemoteDshWeb(
    private val connection: RemoteConnection,
    url: String,
    var name: String,
    val controls: Boolean,
    val official: OfficialDsh?,
    resume: String,
    automatic: Boolean,
    private val failed: (RemoteDshWeb) -> Unit,
    private val changed: (String?) -> Unit,
    private val picker: () -> Unit,
    private val settings: () -> Unit,
) {
    private val root = official?.address?.root ?: requireNotNull(url.toHttpUrlOrNull()).also {
        require(it.isHttps && it.encodedPath == "/" && it.query == null && it.fragment == null &&
            it.username.isEmpty() && it.password.isEmpty() && it.toString() == url && it.host != "remote.deck.invalid")
    }
    private val origin = official?.address?.origin ?: root.toString().removeSuffix("/")
    private val bootstrap = "$origin/__remote/session-bootstrap"
    private val redeem = "$origin/__remote/session"
    private val profile = official?.address?.profile ?: ("deck-remote-" + UUID.randomUUID())
    private var handoffWatch: Job? = null
    private var navigation = 0
    private var pageCommitted = false
    private var checkedNavigation = -1
    private var loginPage = false
    private val context = MutableContextWrapper(connection.applicationContext)
    val view = WebView(context)
    private var parked: RemoteKeepAliveHost? = null
    private var holder: EdgeGestureHost? = null
    val host get() = requireNotNull(holder)

    fun present(activity: RemoteActivity) {
        if (closed) return
        context.baseContext = activity
        activity.devicePanel.bind(view)
        if (holder == null) holder = createHost(activity)
        resumeWindow()
    }

    fun resumeWindow() {
        if (closed) return
        val window = holder ?: return
        parked?.detach(view)
        parked = null
        if (view.parent == null) window.addView(view, ViewGroup.LayoutParams(-1, -1))
        if (pageCommitted && !broken) window.shellInsets.committed(view)
        official?.setBackground(false)
    }

    fun park(display: RemoteKeepAliveHost?, keepWindow: Boolean = false) {
        if (closed) return
        official?.setBackground(true)
        // Compose retains its AndroidView across onStop/onStart. Transfer the
        // document, not that container, and never create a second DSH client.
        if (!keepWindow) {
            holder?.shellInsets?.reset()
            holder?.removeView(view)
            holder = null
            context.baseContext = connection.applicationContext
        }
        if (parked != null) return
        if (display?.attach(view, preserveViewport = true) == true) parked = display
        else if (keepWindow && view.parent == null) holder?.addView(view, ViewGroup.LayoutParams(-1, -1))
    }
    val ready = CompletableDeferred<Boolean>()
    private var closed = false
    private var isolated = false
    private var broken = false
    var session: String? = null
        private set
    var hostPhone = false
        private set

    companion object {
        fun supported() = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) &&
            WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
    }

    private fun allowed(value: String): Boolean {
        official?.let { return it.address.allows(value) }
        val target = value.toHttpUrlOrNull() ?: return false
        return target.isHttps && target.host == root.host && target.port == root.port &&
            target.username.isEmpty() && target.password.isEmpty()
    }

    // The page can briefly show a default composer while the workspace loads.
    // Do not give that session a phone lease during an unattended reconnect.
    private val indicatorOwner = Any()
    private val state = RemoteHostState(connection.scope,
        showActivity = { PhonePreviewPopup.showRemoteActivity(indicatorOwner, it) },
        runningSessions = official?.let { it::hasRunningSessions },
        active = { !closed && !broken && ready.isCompleted && connection.activeWeb(this) },
        lost = { fail("DSH status connection lost") })
    private var visibleComposer: String? = null
    private var resume = resume.takeIf { it.matches(Regex("[a-zA-Z0-9_-]{1,128}")) }.orEmpty()
    private var awaitingResume = automatic || this.resume.isNotEmpty()
    private var updateDocument: ((String) -> Unit)? = null
    fun resumeVisible() {
        if (!connection.foreground || !awaitingResume) return
        if (resume.isEmpty()) {
            awaitingResume = false
            select(visibleComposer)
        }
    }

    fun userInput() {
        if (connection.foreground && awaitingResume) {
            awaitingResume = false
            select(visibleComposer)
        }
    }

    private fun select(value: String?) {
        if (session == value) return
        if (value != null && value != resume) {
            // Reloads must follow the last verified composer, not the one
            // selected when this WebView was originally constructed.
            resume = value
            updateDocument?.invoke(value)
        }
        session = value
        changed(value)
    }

    private var updatePort: JavaScriptReplyProxy? = null
    private var updateJob: Pair<String, CompletableDeferred<Boolean>>? = null
    val canUpdate get() = updatePort != null && updateJob == null && !closed && !broken

    fun finishUpdate() {
        updateJob?.second?.complete(true)
    }

    val updates = RemoteUpdates(connection, this)
    val deviceSettings = RemoteDeviceSettings(connection, this) { connection.activeWeb(this) }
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
        check(connection.activeWeb(this))
        val job = UUID.randomUUID().toString() to CompletableDeferred<JSONObject>()
        query = job
        return try {
            connection.checkHostPlugin(job.first)
            job.second.await()
        } finally {
            if (query === job) query = null
        }
    }

    fun checked(msg: JSONObject): Boolean {
        val job = query ?: return false
        if (job.first != msg.optString("job") || !connection.activeWeb(this)) return false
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
    private fun createHost(activity: RemoteActivity) =
        EdgeGestureHost(activity).apply {
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_YES
            view.importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_YES
            horizontalCapture = { captured }
            onGestureStart = { captured = false }
            listener = EdgeGestureHost.Listener { gesture ->
                if (!closed && !broken) ShellPage.swipe(view,
                    if (gesture == EdgeGestureHost.Gesture.SwipeRight) "right" else "left") { handled ->
                    Log.i("DeckWeb", "navigation handled=$handled")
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

    /** An in-page button and the remote settings menu reveal the same native confirmation. */
    fun showHandoff(sessionId: String, id: String): Boolean {
        val activity = connection.ui ?: return false
        val live = WebPhoneTurns.awaitingHandoff.value ?: return false
        if (live.callId != id || live.session.substringAfter('.') != sessionId ||
            !connection.ownsHandoff(this, live.session, id)) return false
        val current = navigation
        return WebApprovals.showHandoff(activity, indicatorOwner, live) {
            !closed && !broken && navigation == current && connection.ui === activity &&
                connection.ownsHandoff(this, live.session, id)
        }
    }

    private fun clearInteractions() {
        handoffWatch?.cancel()
        handoffWatch = null
        WebApprovals.clear(indicatorOwner)
    }

    private fun fail(reason: String) {
        if (closed || broken) return
        val category = when {
            reason.startsWith("http ") -> "http " + reason.substringAfter("http ").substringBefore(' ').toIntOrNull()
            reason.startsWith("network ") -> "network " + reason.substringAfter("network ").toIntOrNull()
            reason in listOf("navigation", "login", "login expired", "certificate", "renderer") -> reason
            else -> "connection"
        }
        DeckLog.event("remote failed $category")
        Log.w("DeckWeb", reason)
        broken = true
        holder?.shellInsets?.reset()
        state.reset()
        clearInteractions()
        if (!ready.complete(false)) android.os.Handler(android.os.Looper.getMainLooper()).post { if (!closed) failed(this) }
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun open(grant: String, expiresAt: Long, ticket: String = "", token: String = "") {
        if (official == null) require(grant.matches(Regex("[A-Za-z0-9_-]{43}")) && expiresAt > System.currentTimeMillis())
        require(supported())
        WebViewCompat.setProfile(view, profile)
        isolated = true
        official?.attach(view)
        view.isSaveEnabled = false
        ShellPage.configure(view, allowContent = false)
        view.settings.apply {
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            setGeolocationEnabled(false)
        }
        RemoteFiles.attach(this, origin) { connection.ui?.takeIf { connection.foreground }?.files }
        DeckDevicePanel.installPort(view, origin, { connection.ui?.devicePanel }) {
            !closed && !broken && connection.foreground && connection.ownsWeb(this)
        }
        // A native postUrl may send an opaque Origin. Use the upstream same-origin
        // POST + 303 handoff. Only the validated, single-use field enters the form.
        val form = """<!doctype html><meta name="referrer" content="same-origin">
            <meta http-equiv="Content-Security-Policy" content="default-src 'none'; script-src 'unsafe-inline'; form-action 'self'; base-uri 'none'">
            <form method="post" action="/__remote/session"><input type="hidden" name="browserGrant" value="$grant"></form>
            <script>document.forms[0].submit()</script>"""
        // Serve the form once at an actual HTTPS document URL so Chromium
        // attaches same-origin navigation metadata to the POST and its 303.
        val handoff = java.util.concurrent.atomic.AtomicReference(if (official == null) form.toByteArray() else null)
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (closed || broken) return true
                val url = request.url.toString()
                if (allowed(url)) return false
                // During a sign-in, an external HTTPS identity provider may need to
                // navigate the top document. It gets no Deck message listeners.
                if (official != null && !official.authenticated && validSignInUrl(url)) return false
                if (request.isForMainFrame && request.hasGesture() && !request.isRedirect) {
                    connection.ui?.takeIf { connection.foreground }?.files?.external(this@RemoteDshWeb, url)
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
                navigation++
                pageCommitted = false
                holder?.shellInsets?.reset()
                loginPage = false
                if (!allowed(url) && !(official != null && !official.authenticated && validSignInUrl(url))) {
                    view.stopLoading()
                    fail("navigation")
                    return
                }
                official?.navigating()
                connection.ui?.devicePanel?.revoke(view)
                connection.ui?.files?.cancel(this@RemoteDshWeb)
                resetUpdater()
                clearInteractions()
                state.reset()
                visibleComposer = null
                if (ready.isCompleted) awaitingResume = resume.isNotEmpty() || !connection.foreground
                if (hostPhone) {
                    hostPhone = false
                    session = null
                    changed(null)
                } else select(null)
            }

            override fun onPageCommitVisible(view: WebView, url: String) {
                if (official == null) loaded(view, url)
                else if (!closed && !broken && !allowed(url)) connection.showLogin(this@RemoteDshWeb)
            }

            // A hidden WebView may finish navigation without a visible frame.
            // Do not confuse bootstrap, a redirect, or an HTTP error with the app.
            override fun onPageFinished(view: WebView, url: String) {
                if (view.url?.substringBefore('#') == root.toString()) loaded(view, url)
                else if (official != null && !closed && !broken && view.url == url) connection.showLogin(this@RemoteDshWeb)
            }

            private fun loaded(view: WebView, url: String) {
                if (closed || broken || handoff.get() != null || url.substringBefore('#') != root.toString()) return
                val site = official
                if (site == null) { commit(); return }
                val index = navigation
                if (checkedNavigation == index) return
                checkedNavigation = index
                connection.scope.launch {
                    val answer = site.verify(view, loginPage)
                    if (closed || broken || index != navigation) return@launch
                    when (answer) {
                        null -> {
                            val reloaded = ready.isCompleted
                            site.verified(view)
                            commit()
                            if (reloaded && connection.activeWeb(this@RemoteDshWeb)) connection.pluginReady()
                            deviceSettings.refresh()
                            if ((hostPhone || session != null) && connection.activeWeb(this@RemoteDshWeb)) connection.refreshPhone()
                        }
                        "login" -> {
                            val outcome = site.resumeLogin()
                            if (closed || broken || index != navigation) return@launch
                            when (outcome) {
                                null -> connection.showLogin(this@RemoteDshWeb)
                                "reload" -> view.loadUrl(root.toString())
                                else -> { site.problem = outcome; fail("login") }
                            }
                        }
                        else -> { site.problem = answer; fail("DSH check: $answer") }
                    }
                }
            }

            private fun commit() {
                pageCommitted = true
                holder?.shellInsets?.committed(view)
                if (ready.complete(true) || official != null) {
                    DeckLog.event("remote ready")
                    view.clearHistory()
                    view.requestFocus()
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
                if (closed || broken) return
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
        val installer = ShellPage.installer(connection)
        fun script(id: String) = """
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
                let resume = ${JSONObject.quote(id)};
                const expires = Date.now() + 15000;
                const discard = () => { resume = ''; };
                window.addEventListener('pointerdown', discard, { once: true, capture: true });
                window.addEventListener('keydown', discard, { once: true, capture: true });
                window.DeckShellBridge = Object.freeze({
                    phoneProtocol: 2,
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
                        if (!['wireless','shizuku','root','basic'].includes(key) || typeof on !== 'boolean') return {ok:false};
                        return {ok:changeSwitch(key + (on ? ':on' : ':off'))};
                    },
                    requestOperationScreen: value => {
                        if (value === 'main' || value === 'secondary') deviceAction(value);
                    },
                    captureHorizontal: owned => DeckPageGesture.postMessage(owned ? 'capture' : 'release'),
                    getDeviceSettings: () => settingsSnapshot(state),
                    openPermissionTarget: key => {
                        const groups = JSON.parse(state).permissionGroups || [];
                        return groups.some(group => group.rows.some(row => row.key === key)) && deviceAction(key);
                    },
                    openSystemSettings: () => deviceAction('details'),
                    setFloatingPreference: (key, on) => {
                        if (!['floatingWindows','floatingVisible','previewVisible','previewOutside','previewAutoHide'].includes(key) ||
                            typeof on !== 'boolean') return false;
                        return changeSwitch(key + (on ? ':on' : ':off'));
                    },
                    setPreviewAutoHide: on => deviceAction(on ? 'preview:on' : 'preview:off'),
                    setVolumeKeyDarkScreen: on => deviceAction(on ? 'volume:on' : 'volume:off')
                });
                const settingsSnapshot = ${installer}(${JSONObject.quote(origin)}, "");
                port.postMessage('read');
            }
        """.trimIndent()
        var document = WebViewCompat.addDocumentStartJavaScript(view, script(resume), setOf(origin))
        updateDocument = { id ->
            document.remove()
            document = WebViewCompat.addDocumentStartJavaScript(view, script(id), setOf(origin))
        }
        // Replies only return to this page's own DSH requests. No phone lease is granted.
        WebViewCompat.addWebMessageListener(view, "DeckPreviewSessions", setOf(origin)) { source, message, from, main, reply ->
            if (!accept(source, from, main)) return@addWebMessageListener
            val raw = runCatching { message.data }.getOrNull() ?: return@addWebMessageListener
            if (raw.length > 64 * 1024) return@addWebMessageListener
            val data = runCatching { JSONObject(raw) }.getOrNull() ?: return@addWebMessageListener
            if (data.opt("phoneProtocol") == 2 && raw.length < 64) {
                if (!hostPhone) {
                    hostPhone = true
                    connection.bindHostPhone(this)
                }
                return@addWebMessageListener
            }
            if (hostPhone && data.has("hostState") && raw.length < 64) {
                when (data.optString("hostState")) {
                    "running" -> state.report(true)
                    "idle" -> state.report(false)
                    "unavailable" -> state.report(null)
                }
                return@addWebMessageListener
            }
            if (data.opt("watchHandoff") is Boolean && raw.length < 64) {
                val current = navigation
                handoffWatch?.cancel()
                handoffWatch = if (!controls || !data.optBoolean("watchHandoff")) null else
                    WebPhoneTurns.watchHandoff(connection.scope, { wire, id ->
                        connection.ownsHandoff(this, wire, id)
                    }) { state ->
                        check(navigation == current && accept(source, from, main))
                        reply.postMessage(state)
                    }
                return@addWebMessageListener
            }
            // The remote renderer can only reveal the native sheet. It cannot hand the phone back.
            if (data.has("showHandoff")) {
                val id = data.opt("showHandoff") as? String ?: return@addWebMessageListener
                val sourceSession = data.opt("sessionId") as? String ?: return@addWebMessageListener
                showHandoff(sourceSession, id)
                return@addWebMessageListener
            }
            if (data.opt("waiting") is Boolean) {
                val current = navigation
                WebApprovals.update(indicatorOwner, root.host, data) { answer ->
                    check(navigation == current && accept(source, from, main))
                    reply.postMessage(answer)
                }
                return@addWebMessageListener
            }
            data.optJSONArray("active")?.let {
                if (!hostPhone) state.report(it.length() > 0, legacy = true)
                return@addWebMessageListener
            }
            if (raw.length > 320) return@addWebMessageListener
            val opened = data.optString("opened")
            if (opened.matches(Regex("[a-zA-Z0-9_-]{1,128}"))) {
                visibleComposer = opened
                if (awaitingResume && opened != resume && (resume.isNotEmpty() || !connection.foreground)) {
                    return@addWebMessageListener
                }
                awaitingResume = false
                select(opened)
            } else if (data.optString("closed") == visibleComposer) {
                visibleComposer = null
                select(null)
            }
        }
        WebViewCompat.addWebMessageListener(view, "DeckLocationPicker", setOf(origin)) { source, message, from, main, _ ->
            if (accept(source, from, main) && runCatching { message.data }.getOrNull() == "open") picker()
        }
        WebViewCompat.addWebMessageListener(view, "DeckRemoteSettings", setOf(origin)) { source, message, from, main, reply ->
            if (!accept(source, from, main)) return@addWebMessageListener
            val raw = runCatching { message.data }.getOrNull() ?: return@addWebMessageListener
            when (raw) {
                "open" -> settings()
                // The document can still reconnect. Share the first unavailable
                // report's deadline and let a fresh host pulse cancel it.
                "web-offline" -> if (reply === updatePort && ready.isCompleted) state.report(null)
                "update-ready" -> updatePort = reply
                "updates-ready" -> {
                    updatePort = reply
                    unifiedUpdates = true
                    // DSH can install or reload Android Use without reloading this page.
                    if (official != null && ready.isCompleted && connection.activeWeb(this@RemoteDshWeb)) {
                        connection.pluginReady()
                    }
                }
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
        if (official == null) view.loadUrl(bootstrap)
        else {
            official.prepareLogin(ticket, token)
            view.loadUrl(root.toString())
        }
    }

    private fun validSignInUrl(url: String) = url.toHttpUrlOrNull()?.let {
        it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.host != "remote.deck.invalid"
    } == true

    fun cancelLogin() {
        official?.problem = "cancel"
        ready.complete(false)
    }

    private fun accept(source: WebView, from: Uri, main: Boolean): Boolean =
        !closed && !broken && source === view && main && from.toString().trimEnd('/') == origin &&
            (official == null || view.url?.substringBefore('#') == root.toString())

    fun destroy() {
        if (closed) return
        closed = true
        holder?.shellInsets?.reset()
        clearInteractions()
        state.reset()
        updateDocument = null
        parked?.detach(view)
        parked = null
        holder = null
        connection.ui?.devicePanel?.detach(view)
        connection.ui?.files?.cancel(this)
        resetUpdater()
        ready.complete(false)
        select(null)
        (view.parent as? ViewGroup)?.removeView(view)
        view.destroy()
        if (official != null) official.destroy()
        else if (isolated) runCatching { ProfileStore.getInstance().deleteProfile(profile) }
    }
}
