package com.meixu6693.dshdeck.remote

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.runtime.key
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.ui.components.ActionSheet
import com.meixu6693.dshdeck.ui.components.DeckNoticeDialog
import com.meixu6693.dshdeck.ui.components.SheetAction
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.ui.viewinterop.AndroidView
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.animationsOff
import com.meixu6693.dshdeck.ui.theme.appearanceDark
import com.meixu6693.dshdeck.ui.theme.systemBarsFor
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.about.CheckStatus
import com.meixu6693.dshdeck.about.ReleaseInfo
import com.meixu6693.dshdeck.about.ui.UpdateSheet
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.i18n.AppLanguage
import com.meixu6693.dshdeck.setup.ui.SetupPermissionsActivity
import com.meixu6693.dshdeck.ui.MainActivity
import com.meixu6693.dshdeck.webshell.WebShellKeepAliveService
import com.meixu6693.dshdeck.settings.NotificationPermission
import androidx.activity.result.contract.ActivityResultContracts
import java.io.ByteArrayInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import com.meixu6693.dshdeck.setup.ui.ChannelSetup

/** Dedicated packaged client. Neither a host page nor the OAuth browser gets this port. */
class RemoteActivity : ComponentActivity() {
    private val store by lazy { RemoteStore(applicationContext) }
    internal val files = RemoteFiles(this)
    internal val hostName get() = page?.name.orEmpty()
    private var release by mutableStateOf<ReleaseInfo?>(null)
    private var checkingApp = false
    private val phone by lazy { RemotePhone(this) }
    private val sessionOwner = Any()
    private val network = RemoteNetwork {
        dropWeb()
        if (!leaving && selectedBinding != null) {
            WebShellKeepAliveService.reconnecting(this, sessionOwner, selectedName)
        } else WebShellKeepAliveService.disconnected(sessionOwner)
    }
    private var page by mutableStateOf<RemoteDshWeb?>(null)
    private var pluginNotice by mutableStateOf<String?>(null)
    private var settingsOpen by mutableStateOf(false)
    internal var controlling by mutableStateOf(false)
        private set
    private var handoff by mutableStateOf(false)
    internal var selectedBinding: String? = null
        private set
    private var selectedName = ""
    private var confirmedBinding: String? = null
    private var resumedAt = 0L
    private var pickOnResume = false
    private var locationBusy = false
    private val requestNotification = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && network.connected) WebShellKeepAliveService.start(this)
    }
    private var setup by mutableStateOf<RemoteSetup?>(RemoteSetup())
    private var web: WebView? = null
    private var prompt by mutableStateOf<RemotePrompt?>(null)
    private var guide by mutableStateOf<String?>(null)
    private var leaving = false

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLanguage.wrap(newBase))

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            AlertDialog.Builder(this).setMessage(R.string.remote_unsupported)
                .setPositiveButton(R.string.remote_local) { _, _ -> local() }
                .setOnCancelListener { finish() }.show()
            return
        }
        // The signed Dev and release variants keep WebView debugging disabled.
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        val view = WebView(this)
        web = view
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_NO_CACHE
            javaScriptCanOpenWindowsAutomatically = false
        }
        view.isSaveEnabled = false
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                val path = request.url.toString()
                val name = when (path) {
                    PAGE -> "index.html"
                    "$ORIGIN/app.js" -> "app.js"
                    else -> return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden",
                        emptyMap(), ByteArrayInputStream(ByteArray(0)))
                }
                return WebResourceResponse(if (name.endsWith(".js")) "application/javascript" else "text/html",
                    "UTF-8", 200, "OK", mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff"),
                    assets.open("remote/$name"))
            }
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                stopClient()
                if (!intent.getBooleanExtra("recoverRenderer", false)) {
                    intent.putExtra("recoverRenderer", true)
                    intent.removeExtra(TARGET)
                    intent.removeExtra(MANAGE)
                    intent.action = null
                    recreate()
                } else finish()
                return true
            }
        }
        WebViewCompat.addWebMessageListener(view, "DeckRemote", setOf(ORIGIN)) { source, message, origin, main, reply ->
            if (source !== web || !main || origin.toString().trimEnd('/') != ORIGIN || leaving) return@addWebMessageListener
            val raw = runCatching { message.data }.getOrNull() ?: return@addWebMessageListener
            if (raw.length <= 5 * 1024 * 1024) receive(raw, reply)
        }
        setContent {
            val dark = appearanceDark()
            LaunchedEffect(dark) { systemBarsFor(dark) }
            LaunchedEffect(controlling) {
                while (controlling) {
                    kotlinx.coroutines.delay(2500)
                    if (controlling && !phoneServiceReady(this@RemoteActivity)) {
                        revokePhone()
                        guide = "helper"
                    }
                }
            }
            DeckTheme(dark = dark, reduceMotion = animationsOff(this@RemoteActivity)) {
                val screen = setup
                val current = page
                Box(Modifier.fillMaxSize()) {
                    // This control WebView never renders remote HTML or receives user input.
                    AndroidView(factory = { view }, modifier = Modifier.size(1.dp), update = {
                        it.alpha = 0f
                        it.importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    })
                    if (current != null) key(current) {
                        AndroidView(factory = { current.host }, modifier = Modifier.fillMaxSize()
                            .windowInsetsPadding(WindowInsets.safeDrawing))
                    }
                    if (screen != null) RemoteSetupScreen(screen, window, ::openBrowser,
                        retryAction = { action("recovery", it) }) { local(skipped = true) }
                    prompt?.let { key(it) { PromptSheet(it) } }
                    if (screen == null && current != null) {
                        files.Dialogs()
                        release?.let { update ->
                            UpdateSheet(update, BuildConfig.VERSION_NAME, BuildConfig.VERSION_NAME.contains("-"),
                                onOpenUrl = { url ->
                                    release = null
                                    if (Uri.parse(url).scheme == "https") runCatching {
                                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                    }
                                }, onDismiss = { release = null })
                        }
                        guide?.let { step ->
                            PluginGuide(step, { guide = null }) { command ->
                                guide = null
                                when (command) {
                                    "permissions" -> startActivity(SetupPermissionsActivity.intent(
                                        this@RemoteActivity, phoneSetup = true))
                                    "phone" -> current.session?.let { action("phone", it) }
                                        ?: toast(getString(R.string.remote_select_session))
                                    else -> action(command)
                                }
                            }
                        }
                        BackHandler {
                            current.back { if (current === page) settingsOpen = true }
                        }
                        pluginNotice?.let {
                            DeckNoticeDialog(it, { pluginNotice = null }, title = getString(R.string.remote_plugin))
                        }
                        if (settingsOpen) ActionSheet(getString(R.string.remote_deck_settings), buildList {
                            add(SheetAction(getString(R.string.remote_switch_place, current.name), DeckIcons.Screens) {
                                action("location")
                            })
                            if (handoff) add(SheetAction(getString(R.string.remote_handoff), DeckIcons.Link) {
                                action("handoff")
                            })
                            if (!current.controls) {
                                add(SheetAction(getString(R.string.remote_phone_help), DeckIcons.Shield) {
                                    guide = "noStream"
                                })
                            } else {
                                add(SheetAction(getString(if (controlling) R.string.remote_stop_control
                                    else R.string.remote_use_phone), DeckIcons.Shield) {
                                    controlSession(current)
                                })
                            }
                            add(SheetAction(getString(R.string.remote_permissions), DeckIcons.Terminal) {
                                startActivity(SetupPermissionsActivity.intent(this@RemoteActivity, phoneSetup = true))
                            })
                            if (!current.unifiedUpdates) add(SheetAction(getString(R.string.remote_update), DeckIcons.Refresh) {
                                action("update")
                            })
                            add(SheetAction(getString(R.string.remote_disconnect), DeckIcons.Power, destructive = true) {
                                action("disconnect")
                            })
                        }, onDismiss = { settingsOpen = false })
                    }
                }
            }
        }
        view.loadUrl(PAGE)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == WebShellKeepAliveService.PICK_LOCATION) pickOnResume = true
    }

    internal fun activeWeb(candidate: RemoteDshWeb) =
        !leaving && page === candidate && network.connected && setup == null

    override fun onPostResume() {
        super.onPostResume()
        resumedAt = android.os.SystemClock.elapsedRealtime()
        page?.deviceSettings?.refresh()
        if (pickOnResume && !leaving) {
            pickOnResume = false
            settingsOpen = false
            guide = null
            pluginNotice = null
            if (setup?.kind == "retry") action("recovery", "manage") else action("location")
        }
    }

    internal fun phoneSession(session: String) = !leaving && network.connected && page?.session == session

    internal fun checkAppUpdate() {
        if (checkingApp) return
        val current = page ?: return
        checkingApp = true
        toast(getString(R.string.remote_updating_app))
        lifecycleScope.launch {
            try {
                val checker = (application as DeckApp).updates
                val state = withContext(Dispatchers.IO) {
                    checker.check(manual = true)
                    checker.state.value
                }
                if (!activeWeb(current)) return@launch
                when {
                    state.status == CheckStatus.Failed -> toast(getString(R.string.about_offline_toast))
                    state.update != null -> release = state.update
                    else -> toast(getString(R.string.about_up_to_date_toast))
                }
            } catch (_: Exception) {
                if (activeWeb(current)) toast(getString(R.string.about_offline_toast))
            } finally { checkingApp = false }
        }
    }

    internal fun toast(message: String) {
        if (!leaving && message.isNotBlank()) android.widget.Toast.makeText(this,
            message.take(150), android.widget.Toast.LENGTH_LONG).show()
    }

    internal fun controlSession(current: RemoteDshWeb) {
        if (!activeWeb(current)) return
        if (!current.controls) { guide = "noStream"; return }
        if (controlling) revokePhone()
        else current.session?.let { action("phone", it) } ?: toast(getString(R.string.remote_select_session))
    }

    internal fun updatePlugin(job: String) = action("update", job)

    private fun action(command: String, session: String = "") {
        if (leaving) return
        val data = JSONObject().put("command", command).put("session", session)
        web?.evaluateJavascript("window.dispatchEvent(new CustomEvent('deck-action',{detail:$data}))", null)
    }

    internal fun revokePhone() {
        phone.forget()
        suspendPhone()
    }

    private fun suspendPhone() {
        phone.close()
        controlling = false
        handoff = false
        action("revoke")
        page?.deviceSettings?.refresh()
    }

    private fun dropWeb() {
        val old = page
        page = null
        release = null
        pluginNotice = null
        guide = null
        settingsOpen = false
        suspendPhone()
        old?.destroy()
    }

    private suspend fun openWeb(msg: JSONObject): Boolean {
        require(!leaving && network.connected && page == null)
        if (!RemoteDshWeb.supported()) return false
        val next = RemoteDshWeb(this, msg.getString("url"), label(msg.getString("name")),
            msg.optBoolean("controls"), msg.optString("resume"), failed = {
                if (page === it) {
                    dropWeb()
                    action("failed")
                }
            }, changed = { session ->
                if (page != null) {
                    if (session == null) {
                        revokePhone()
                        action("sessionClosed")
                    } else {
                        if (controlling || !phone.canResume(selectedBinding, session)) revokePhone()
                        action("session", session)
                    }
                }
            }, picker = {
                if (page != null && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) action("location")
            }, settings = {
                if (page != null && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) settingsOpen = true
            })
        var success = false
        try {
            next.open(msg.getString("browserGrant"), msg.getLong("expiresAt"))
            page = next
            // Background rendering is throttled. Count active waiting time,
            // while still bounding an abandoned navigation in wall-clock time.
            success = withTimeoutOrNull(180000L) {
                var remaining = 45000L
                while (!next.ready.isCompleted && remaining > 0 && page === next && network.connected) {
                    val foreground = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                    val done = withTimeoutOrNull(500L) { next.ready.await() }
                    if (done != null) return@withTimeoutOrNull done
                    if (foreground) remaining -= 500
                }
                if (remaining == 0L) android.util.Log.i("DeckWeb", "foreground navigation timeout")
                next.ready.isCompleted && next.ready.await()
            } == true && !leaving && page === next && network.connected
            return success
        } finally {
            if (!success) {
                if (page === next) dropWeb() else next.destroy()
            }
        }
    }

    private fun announce(name: String) {
        require(network.connected)
        WebShellKeepAliveService.connected(this, sessionOwner, label(name))
        val prefs = getSharedPreferences("deck-entry", MODE_PRIVATE)
        if (NotificationPermission.canRequest(this) && !prefs.getBoolean("askedNotifications", false) &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            prefs.edit().putBoolean("askedNotifications", true).apply()
            requestNotification.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun receive(raw: String, reply: JavaScriptReplyProxy) {
        val msg = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val id = msg.optLong("id", -1)
        if (id < 1) return
        val op = msg.optString("op")
        fun emit(data: JSONObject) {
            if (web != null && !leaving) runCatching { reply.postMessage(data.toString()) }
                .onFailure { stopClient(); finish() }
        }
        if (op.startsWith("socket.")) {
            runCatching { network.socket(msg, ::emit) }.onFailure {
                emit(JSONObject().put("id", id).put("event", "close").put("error", true).put("code", 1006))
            }
            return
        }
        lifecycleScope.launch {
            val result = JSONObject().put("id", id)
            try {
                val value = dispatch(op, msg)
                result.put("value", if (value == null || value === Unit) JSONObject.NULL else value)
            } catch (error: Exception) {
                if (op == "web.open" || op == "connected") {
                    android.util.Log.w("DeckWeb", "$op ${error.javaClass.simpleName}")
                }
                result.put("error", true)
            }
            emit(result)
        }
    }

    private suspend fun waitForRetry(msg: JSONObject): String {
        val name = label(msg.optString("name")).ifBlank { selectedName }
        if (setup?.kind != "retry" || setup?.data?.optString("name") != name) {
            setup?.result?.complete(null)
            setup = RemoteSetup(JSONObject().put("kind", "retry").put("name", name))
        }
        val screen = setup
        val connectivity = getSystemService(android.net.ConnectivityManager::class.java)
        val started = resumedAt
        val networkAtStart = connectivity.activeNetwork
        val until = android.os.SystemClock.elapsedRealtime() + msg.optInt("seconds").coerceIn(1, 30) * 1000L
        while (!leaving && screen === setup) {
            val active = connectivity.activeNetwork
            val elapsed = android.os.SystemClock.elapsedRealtime() >= until
            if (active != null && (elapsed || active != networkAtStart || started != resumedAt)) break
            if (elapsed) break
            kotlinx.coroutines.delay(400)
        }
        return "again"
    }

    private fun clearSelection() {
        selectedBinding = null
        selectedName = ""
        confirmedBinding = null
        revokePhone()
        WebShellKeepAliveService.disconnected(sessionOwner)
    }

    private suspend fun dispatch(op: String, msg: JSONObject): Any? = when (op) {
        "api" -> network.api(msg)
        "online" -> network.connected && page != null
        "retry" -> waitForRetry(msg)
        "foreground" -> lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        "setup" -> {
            val kind = msg.getString("kind")
            if (kind == "web") require(page != null && network.connected)
            if (kind == "scanner" && page != null) revokePhone()
            val next = if (kind == "web") null else RemoteSetup(msg)
            setup?.result?.complete(null)
            setup = next
            if (next == null) page?.deviceSettings?.refresh()
            if (kind in setOf("login", "oauth", "phone", "hosts", "scanner", "origin", "verifyHost", "pairCode", "pairWait")) next?.result?.await() else null
        }
        "skip" -> local(skipped = true)
        "signedIn" -> rememberMode(this, true)
        "load" -> withContext(Dispatchers.IO) {
            JSONObject().put("state", store.load()).put("target", intent.getStringExtra(TARGET))
                .put("fromLocal", intent.getBooleanExtra(FROM_LOCAL, false))
                .put("manage", intent.getStringExtra(MANAGE)?.let { JSONObject(it) })
                .put("fromSetup", intent.getBooleanExtra(FROM_SETUP, false))
                .put("picker", intent.action == WebShellKeepAliveService.PICK_LOCATION)
        }
        "connected" -> announce(msg.getString("name"))
        "rename" -> {
            if (msg.optBoolean("active") && network.connected) {
                page?.name = label(msg.getString("name"))
                page?.let {
                    WebShellKeepAliveService.connected(this, sessionOwner, it.name)
                    it.deviceSettings.refresh()
                }
            }
            toast(getString(if (msg.has("name")) R.string.remote_name_saved else R.string.remote_name_failed))
        }
        "locations" -> if (locationBusy || prompt != null) null else {
            locationBusy = true
            try { chooseLocation(this, msg.getJSONArray("hosts"), msg.getString("current")) }
            finally { locationBusy = false }
        }
        "returnLocal" -> local()
        "store" -> withContext(Dispatchers.IO) { store.save(msg.getString("value")) }
        "forget" -> {
            val ok = confirm(getString(R.string.remote_forget), getString(R.string.remote_forget_detail))
            if (ok) {
                network.disconnect()
                withContext(Dispatchers.IO) { store.clear() }
            }
            ok
        }
        "connect" -> {
            val binding = msg.getString("binding")
            val continuing = selectedBinding == binding && msg.optBoolean("automatic")
            val ok = continuing || confirm(getString(R.string.remote_connect, label(msg.getString("host"))),
                getString(R.string.remote_risk, msg.getString("fingerprint")),
                automatic = msg.optBoolean("automatic"), connect = true)
            confirmedBinding = if (ok) binding else null
            if (!ok && !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) "background" else ok
        }
        "selection.clear" -> clearSelection()
        "select" -> {
            val binding = msg.getString("binding")
            require(binding == confirmedBinding)
            confirmedBinding = null
            if (binding != selectedBinding) revokePhone()
            selectedBinding = binding
            selectedName = label(msg.getString("name"))
            WebShellKeepAliveService.reconnecting(this, sessionOwner, selectedName)
        }
        "authorize" -> {
            require(selectedBinding == msg.getString("binding"))
            network.authorize(msg.getString("gateway"))
        }
        "web.supported" -> RemoteDshWeb.supported()
        "web.open" -> openWeb(msg)
        "web.close" -> dropWeb()
        "pair.error" -> toast(getString(when (msg.optString("problem")) {
            "invalid" -> R.string.remote_scan_invalid
            "used" -> R.string.remote_scan_expired
            "conflict" -> R.string.remote_scan_conflict
            "required" -> R.string.remote_pair_required
            else -> R.string.remote_scan_failed
        }))
        "notice" -> toast(msg.optString("text"))
        "disconnect" -> network.disconnect()
        "permissions" -> startActivity(SetupPermissionsActivity.intent(this, phoneSetup = true))
        "bundle" -> bundle(msg)
        "phone.resume" -> {
            val id = msg.getString("session")
            page?.session == id && !controlling && phone.canResume(selectedBinding, id)
        }
        "phone.open" -> {
            val current = requireNotNull(page)
            require(activeWeb(current) && current.controls && current.session == msg.getString("session"))
            phone.open(msg)
        }
        "phone.state" -> {
            controlling = page != null && phone.owns(msg.optString("handle")) && msg.optBoolean("active")
            if (controlling) phone.remember(msg.getString("handle"), requireNotNull(selectedBinding))
            handoff = controlling && msg.optBoolean("handoff")
            page?.deviceSettings?.refresh()
            val step = msg.optString("setup")
            if (page != null && step in setOf("helper", "grant", "upgrade")) guide = step
            else toast(msg.optString("reason"))
        }
        "phone.rpc" -> { require(network.connected); phone.rpc(msg) }
        "phone.handoff" -> { require(network.connected); phone.handoff(msg) }
        "phone.cancel" -> phone.cancel(msg)
        "phone.close" -> phone.close(msg.getString("handle"))
        "switch.confirm" -> confirm(getString(R.string.remote_switch), getString(R.string.remote_kept))
        "local" -> local()
        else -> error("Invalid request")
    }

    private suspend fun bundle(msg: JSONObject): Boolean {
        val current = page ?: return false
        if (!network.connected) return false
        if (msg.has("job") && !current.updates.owns(msg)) return false
        if (msg.has("job") && msg.getString("state") !in setOf("webAvailable", "webUpdate")) {
            return current.updates.pluginResult(msg)
        }
        val installed = msg.optString("installed")
        pluginNotice = when (msg.getString("state")) {
            "webAvailable" -> return current.canUpdate
            "webUpdate" -> return current.updatePlugin(installed, msg.getString("target"))
            "confirm" -> {
                val accepted = confirm(getString(R.string.remote_update),
                    getString(R.string.remote_plugin_confirm, installed, msg.getString("target")))
                return accepted && page === current && network.connected
            }
            "missing", "disabled", "guide", "noStream", "upgrade" -> {
                guide = when {
                    msg.getString("state") == "guide" -> if (current.controls) "grant" else "noStream"
                    else -> msg.getString("state")
                }
                null
            }
            "readonly" -> getString(R.string.remote_plugin_manual)
            "latest" -> if (msg.optBoolean("needsUpgrade")) getString(R.string.remote_bridge_required)
                else getString(R.string.remote_plugin_latest, installed)
            "updated" -> {
                current.finishUpdate()
                getString(R.string.remote_plugin_updated, installed)
            }
            "unverified" -> getString(R.string.remote_plugin_verify)
            "unknown" -> getString(R.string.remote_plugin_check)
            else -> null
        }
        return true
    }

    internal fun label(name: String) = name.replace(Regex("[\\p{Cc}\\p{Cf}]"), "").take(64)

    internal suspend fun confirm(
        title: String, detail: String, owner: String? = null, id: String? = null,
        automatic: Boolean = false, connect: Boolean = false,
    ): Boolean {
        if (prompt != null || locationBusy || leaving || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return false
        val next = RemotePrompt(title, detail, owner, id, automatic, connect)
        prompt = next
        return try {
            next.answer.await() && !leaving && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        } finally {
            if (prompt === next) prompt = null
        }
    }

    internal fun cancelPrompt(owner: String, id: String? = null) {
        prompt?.takeIf { it.owner == owner && (id == null || it.id == id) }?.dismiss()
    }

    private fun openBrowser(value: String) {
        val url = Uri.parse(value)
        if (url.scheme != "https" || url.authority != RemoteNetwork.HOST) return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, url).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: android.content.ActivityNotFoundException) {
            android.widget.Toast.makeText(this, R.string.remote_no_browser, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun local(skipped: Boolean = false) {
        if (leaving) return
        stopClient()
        rememberMode(this, false)
        if (intent.getBooleanExtra(FROM_SETUP, false) && !ChannelSetup(this).completed) {
            finish()
            return
        }
        if (!intent.getBooleanExtra(FROM_LOCAL, false) || !ChannelSetup(this).completed) {
            startActivity(Intent(this, MainActivity::class.java).apply { if (!skipped) action = ACTION_LOCAL })
        }
        finish()
    }

    private fun stopClient() {
        if (leaving) return
        leaving = true
        clearSelection()
        setup?.result?.complete(null)
        prompt?.dismiss()
        network.destroy()
    }

    override fun onPause() {
        prompt?.dismiss()
        super.onPause()
    }

    override fun onDestroy() {
        stopClient()
        web?.let {
            (it.parent as? android.view.ViewGroup)?.removeView(it)
            it.destroy()
        }
        web = null
        super.onDestroy()
    }

    companion object {
        private const val TARGET = "selected_remote"
        private const val MANAGE = "manage_remote"
        internal const val FROM_SETUP = "from_setup"
        private const val FROM_LOCAL = "from_local"
        private const val ORIGIN = "https://remote.deck.invalid"
        private const val PAGE = "$ORIGIN/index.html"
        const val ACTION_LOCAL = "com.meixu6693.dshdeck.LOCAL"
        internal fun chooseFromLocal(activity: ComponentActivity, active: () -> Boolean) {
            activity.lifecycleScope.launch {
                val saved = withContext(Dispatchers.IO) {
                    runCatching { RemoteStore(activity).load()?.let { JSONObject(it) } }.getOrNull()
                }
                if (!active()) return@launch
                val hosts = saved?.optJSONArray("hosts") ?: JSONArray()
                val target = chooseLocation(activity, hosts, "local", saved?.has("credentials") == true, active) ?: return@launch
                if (!active() || target.optString("action") == "local") return@launch
                activity.startActivity(Intent(activity, RemoteActivity::class.java)
                    .putExtra(FROM_LOCAL, true).putExtra(MANAGE, target.toString())
                    .putExtra(TARGET, target.optString("id")))
            }
        }

        internal fun preferred(context: Context) =
            context.getSharedPreferences("deck-entry", MODE_PRIVATE).getBoolean("remote", false)
        internal fun rememberMode(context: Context, remote: Boolean) {
            context.getSharedPreferences("deck-entry", MODE_PRIVATE).edit().putBoolean("remote", remote).apply()
        }
    }
}
