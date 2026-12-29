package com.meixu6693.dshdeck.remote

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.webkit.WebView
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
import com.meixu6693.dshdeck.ui.components.SheetAction
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.ui.viewinterop.AndroidView
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.animationsOff
import com.meixu6693.dshdeck.ui.theme.appearanceDark
import com.meixu6693.dshdeck.ui.theme.systemBarsFor
import com.meixu6693.dshdeck.BuildConfig
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.i18n.AppLanguage
import com.meixu6693.dshdeck.ui.MainActivity
import com.meixu6693.dshdeck.webshell.WebShellKeepAliveService
import com.meixu6693.dshdeck.settings.NotificationPermission
import androidx.activity.result.contract.ActivityResultContracts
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
    internal val devicePanel = com.meixu6693.dshdeck.webshell.DeckDevicePanel(this, remote = true)
    internal val hostName get() = page?.name.orEmpty()
    private val phone by lazy { RemotePhone(this) }
    private val sessionOwner = Any()
    private val network = RemoteNetwork {
        dropWeb()
        if (!leaving && selectedBinding != null) {
            WebShellKeepAliveService.reconnecting(this, sessionOwner, selectedName)
        } else WebShellKeepAliveService.disconnected(sessionOwner)
    }
    private var page by mutableStateOf<RemoteDshWeb?>(null)
    private val connected get() = network.connected || page?.official?.authenticated == true
    private val developerChannel get() = packageName == com.meixu6693.dshdeck.about.AppUpdateChannelRule.DEV_PACKAGE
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
    private var directoryProbe by mutableStateOf<RemoteHosts?>(null)
    private val locationBusy get() = directoryProbe != null
    private val devicePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        page?.deviceSettings?.refresh()
    }
    internal fun requestDevicePermission(name: String) = devicePermission.launch(name)
    private val requestNotification = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && connected) WebShellKeepAliveService.start(this)
    }
    private var setup by mutableStateOf<RemoteSetup?>(RemoteSetup())
    private var web: WebView? = null
    private var keepHost: RemoteKeepAliveHost? = null
    private var controllerHosted = false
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
        configureController(view, gone = {
            stopClient()
            if (!intent.getBooleanExtra("recoverRenderer", false)) {
                intent.putExtra("recoverRenderer", true)
                intent.removeExtra(TARGET)
                intent.removeExtra(MANAGE)
                intent.action = null
                recreate()
            } else finish()
        }) { raw, reply -> if (!leaving && web === view) receive(raw, reply) }
        val host = runCatching { RemoteKeepAliveHost(applicationContext) }
            .onFailure { Log.w("DeckRemote", "remote keepalive display unavailable", it) }
            .getOrNull()
        if (host != null && host.attach(view)) {
            keepHost = host
            controllerHosted = true
        } else host?.close()
        setContent {
            val dark = appearanceDark()
            LaunchedEffect(dark) { systemBarsFor(dark) }
            // A helper can become available after the user returns from
            // Shizuku or changes the connection in DSH's device settings.
            LaunchedEffect(page) {
                val current = page ?: return@LaunchedEffect
                var ready = phoneServiceReady(this@RemoteActivity)
                while (page === current) {
                    kotlinx.coroutines.delay(2500)
                    val available = phoneServiceReady(this@RemoteActivity)
                    if (available && !ready && page === current) action("phoneReady")
                    if (!available && controlling) revokePhone()
                    ready = available
                }
            }
            DeckTheme(dark = dark, reduceMotion = animationsOff(this@RemoteActivity)) {
                val screen = setup
                val current = page
                Box(Modifier.fillMaxSize()) {
                    // Prefer the private-display host so background throttling cannot stop
                    // the client's polling and retries. The Activity copy is only a fallback.
                    if (!controllerHosted) AndroidView(factory = { view }, modifier = Modifier.size(1.dp), update = {
                        it.alpha = 0f
                        it.importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    })
                    if (current != null) key(current) {
                        AndroidView(factory = { current.host }, modifier = Modifier.fillMaxSize()
                            .windowInsetsPadding(WindowInsets.safeDrawing))
                    }
                    if (screen != null) RemoteSetupScreen(screen, window, ::openBrowser,
                        retryAction = { action("recovery", it) }) {
                        if (screen.kind == "openingWeb" && current?.official != null) current.cancelLogin()
                        else local(skipped = true)
                    }
                    prompt?.let { key(it) { PromptSheet(it) } }
                    if (screen == null && current != null) {
                        guide?.let { step ->
                            PluginGuide(step, { guide = null }) { command ->
                                guide = null
                                action(command)
                            }
                        }
                        BackHandler {
                            if (current.official?.waiting == true) {
                                if (current.ready.isCompleted) action("disconnect") else current.cancelLogin()
                            } else current.back { if (current === page) settingsOpen = true }
                        }
                        if (settingsOpen) ActionSheet(getString(R.string.remote_deck_settings), buildList {
                            add(SheetAction(getString(R.string.remote_switch_place, current.name), DeckIcons.Screens) {
                                action("location")
                            })
                            if (handoff) add(SheetAction(getString(R.string.remote_handoff), DeckIcons.Link) {
                                action("handoff")
                            })
                            add(SheetAction(getString(R.string.remote_disconnect), DeckIcons.Power, destructive = true) {
                                action("disconnect")
                            })
                        }, onDismiss = { settingsOpen = false })
                    }
                }
            }
        }
        view.loadUrl(CONTROLLER_PAGE)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == WebShellKeepAliveService.PICK_LOCATION) pickOnResume = true
    }

    internal fun ownsWeb(candidate: RemoteDshWeb) = !leaving && page === candidate && setup == null &&
        candidate.official?.authenticated != false

    internal fun activeWeb(candidate: RemoteDshWeb) = ownsWeb(candidate) && connected

    internal fun showLogin(candidate: RemoteDshWeb) {
        if (leaving || page !== candidate || candidate.official == null) return
        candidate.official.needsLogin()
        setup?.result?.complete(null)
        setup = null
    }

    override fun onPostResume() {
        super.onPostResume()
        resumedAt = android.os.SystemClock.elapsedRealtime()
        page?.deviceSettings?.refresh()
        if (pickOnResume && !leaving) {
            pickOnResume = false
            settingsOpen = false
            guide = null
            if (setup?.kind == "retry") action("recovery", "manage") else action("location")
        }
    }

    override fun onStart() {
        super.onStart()
        page?.official?.setBackground(false)
    }

    override fun onStop() {
        page?.official?.setBackground(true)
        super.onStop()
    }

    internal fun phoneSession(session: String) = !leaving && connected && page?.session == session

    internal fun toast(message: String) {
        if (!leaving && message.isNotBlank()) android.widget.Toast.makeText(this,
            message.take(150), android.widget.Toast.LENGTH_LONG).show()
    }

    internal fun refreshPhone() = action("phoneReady")
    internal fun pluginReady() = action("pluginReady")
    internal fun checkHostPlugin(job: String) = action("checkPlugin", job)
    internal fun updatePlugin(job: String) = action("update", job)

    private fun action(command: String, session: String = "") {
        if (leaving) return
        val data = JSONObject().put("command", command).put("session", session)
        web?.evaluateJavascript("window.dispatchEvent(new CustomEvent('deck-action',{detail:$data}))", null)
    }

    internal fun revokePhone() {
        phone.close()
        controlling = false
        handoff = false
        action("revoke")
        page?.deviceSettings?.refresh()
    }

    private fun dropWeb() {
        val old = page
        page = null
        guide = null
        settingsOpen = false
        revokePhone()
        old?.destroy()
    }

    private suspend fun openWeb(msg: JSONObject): Any {
        require(!leaving && page == null)
        if (!RemoteDshWeb.supported()) return false
        val url = msg.getString("url")
        val direct = if (msg.optBoolean("official")) {
            val address = OfficialAddress(msg.getString("deviceId"), url)
            val binding = msg.getString("binding")
            val fields = JSONArray(binding)
            require(!network.connected && binding == selectedBinding && fields.length() == 3 &&
                fields.getString(0) == "web" && fields.getString(1) == address.id && fields.getString(2) == url)
            OfficialDsh(address, binding, msg.optBoolean("fresh"), developerChannel, keepHost)
        } else { require(network.connected); null }
        val next = RemoteDshWeb(this, url, label(msg.getString("name")),
            msg.optBoolean("controls"), direct, msg.optString("resume"), failed = {
                if (page === it) {
                    dropWeb()
                    action("failed")
                }
            }, changed = { session ->
                if (page != null) {
                    revokePhone()
                    if (session == null) {
                        action("sessionClosed")
                    } else {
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
            page = next
            next.open(msg.optString("browserGrant"), msg.optLong("expiresAt"), msg.optString("ticket"), msg.optString("token"))
            // Background rendering is throttled. Count active waiting time,
            // while still bounding an abandoned navigation in wall-clock time.
            success = withTimeoutOrNull(if (direct == null) 180000L else 900000L) {
                var remaining = 45000L
                while (!next.ready.isCompleted && remaining > 0 && page === next && (direct != null || connected)) {
                    val foreground = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                    val done = withTimeoutOrNull(500L) { next.ready.await() }
                    if (done != null) return@withTimeoutOrNull done
                    if (foreground && direct?.waiting != true) remaining -= 500
                }
                if (remaining == 0L) android.util.Log.i("DeckWeb", "foreground navigation timeout")
                next.ready.isCompleted && next.ready.await()
            } == true && !leaving && page === next && connected
            if (!success && direct != null) return direct.problem
            return success
        } finally {
            if (!success) {
                if (page === next) dropWeb() else next.destroy()
            }
        }
    }

    private fun announce(name: String) {
        require(connected)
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
        "online" -> connected && page != null
        "retry" -> waitForRetry(msg)
        "foreground" -> lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        "setup" -> {
            val kind = msg.getString("kind")
            if (kind == "web") require(page != null && connected)
            if ((kind == "login" || kind == "scanner") && page != null) revokePhone()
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
            if (msg.optBoolean("active") && connected) {
                page?.name = label(msg.getString("name"))
                page?.let {
                    WebShellKeepAliveService.connected(this, sessionOwner, it.name)
                    it.deviceSettings.refresh()
                }
            }
            toast(getString(if (msg.has("name")) R.string.remote_name_saved else R.string.remote_name_failed))
        }
        "locations" -> if (locationBusy || prompt != null) null else {
            val hosts = RemoteHosts(msg.getString("requestId"))
            directoryProbe = hosts
            try { chooseLocation(this, msg.getJSONArray("hosts"), msg.getString("current"), hosts) }
            finally { directoryProbe = null }
        }
        "presence" -> directoryProbe?.receive(msg)
        "returnLocal" -> local()
        "store" -> withContext(Dispatchers.IO) { store.save(msg.getString("value")) }
        "logout" -> confirm(getString(R.string.remote_forget), getString(R.string.remote_forget_detail))
        "connect" -> {
            val binding = msg.getString("binding")
            // Accept automatic recovery only for the exact saved membership and pin.
            val continuing = msg.optBoolean("automatic") && (selectedBinding == binding ||
                selectedBinding == null && withContext(Dispatchers.IO) { store.matches(binding) })
            val detail = if (msg.has("address")) {
                val fields = JSONArray(binding)
                val mount = OfficialAddress(fields.getString(1), msg.getString("address"))
                require(fields.getString(0) == "web" && fields.getString(2) == mount.root.toString())
                getString(R.string.remote_official_risk, mount.root.toString())
            } else getString(R.string.remote_risk, msg.getString("fingerprint"))
            val ok = continuing || confirm(getString(R.string.remote_connect, label(msg.getString("host"))),
                detail,
                connect = true)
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
        "official.forget" -> {
            val id = msg.getString("siteId")
            require(page?.official?.address?.id != id)
            OfficialDsh.forget(id)
        }
        "official.dev" -> developerChannel
        "official.request" -> {
            val owner = requireNotNull(page)
            val direct = requireNotNull(owner.official)
            require(activeWeb(owner) && direct.binding == selectedBinding)
            val result = direct.dispatch(msg)
            // A bridge 401 invalidates authentication before dispatch returns.
            // Preserve only its status so the controller waits for sign-in.
            if (result.optInt("status") == 401 && !leaving && page === owner && direct.binding == selectedBinding) {
                JSONObject().put("status", 401)
            } else {
                require(activeWeb(owner) && direct.binding == selectedBinding)
                result
            }
        }
        "official.reload" -> {
            val owner = requireNotNull(page)
            require(activeWeb(owner) && owner.official?.binding == selectedBinding)
            owner.view.reload()
        }
        "pair.error" -> toast(getString(when (msg.optString("problem")) {
            "https" -> R.string.remote_https_required
            "invalid" -> R.string.remote_scan_invalid
            "used" -> R.string.remote_scan_expired
            "conflict" -> R.string.remote_scan_conflict
            "required" -> R.string.remote_pair_required
            else -> R.string.remote_scan_failed
        }))
        "notice" -> toast(msg.optString("text"))
        "disconnect" -> network.disconnect()
        "bundle" -> bundle(msg)
        "plugin.checked" -> page?.checked(msg)
        "phone.open" -> {
            val current = requireNotNull(page)
            require(activeWeb(current) && current.controls && current.session == msg.getString("session"))
            phone.open(msg)
        }
        "phone.state" -> {
            if (phone.superseded(msg.optString("handle"))) false else {
                controlling = page != null && phone.owns(msg.optString("handle")) && msg.optBoolean("active")
                handoff = controlling && msg.optBoolean("handoff")
                page?.deviceSettings?.refresh()
                val step = msg.optString("setup")
                if (page != null && step in setOf("grant", "upgrade")) guide = step
                else toast(msg.optString("reason"))
            }
        }
        "phone.rpc" -> { require(connected); phone.rpc(msg) }
        "phone.handoff" -> { require(connected); phone.handoff(msg) }
        "phone.cancel" -> phone.cancel(msg)
        "phone.close" -> phone.close(msg.getString("handle"))
        "local" -> local()
        else -> error("Invalid request")
    }

    private suspend fun bundle(msg: JSONObject): Boolean {
        val current = page ?: return false
        if (!connected) return false
        val state = msg.getString("state")
        if (msg.has("job")) {
            if (!current.updates.owns(msg)) return false
            return when (state) {
                "webAvailable" -> current.canUpdate
                "webUpdate" -> current.updatePlugin(msg.getString("installed"), msg.getString("target"))
                else -> current.updates.pluginResult(msg)
            }
        }
        when (state) {
            "missing", "disabled", "load", "noStream", "upgrade" -> guide = when {
                current.official == null -> state
                state == "missing" -> "install"
                state == "disabled" -> "enable"
                state == "upgrade" -> "officialUpgrade"
                else -> state
            }
            "guide" -> guide = if (current.controls) "grant" else "noStream"
            "ready" -> guide = null
            else -> return false
        }
        return true
    }

    internal fun label(name: String) = name.replace(Regex("[\\p{Cc}\\p{Cf}]"), "").take(64)

    private suspend fun confirm(
        title: String, detail: String,
        connect: Boolean = false,
    ): Boolean {
        if (prompt != null || locationBusy || leaving || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return false
        val next = RemotePrompt(title, detail, connect)
        prompt = next
        return try {
            next.answer.await() && !leaving && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        } finally {
            if (prompt === next) prompt = null
        }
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
        page?.destroy()
        keepHost?.let { host ->
            web?.let { host.detach(it) }
            host.close()
        }
        keepHost = null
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
        const val ACTION_LOCAL = "com.meixu6693.dshdeck.LOCAL"
        internal fun chooseFromLocal(activity: ComponentActivity, active: () -> Boolean) {
            activity.lifecycleScope.launch {
                val saved = withContext(Dispatchers.IO) {
                    runCatching { RemoteStore(activity).load()?.let { JSONObject(it) } }.getOrNull()
                }
                if (!active()) return@launch
                val hosts = savedHostRows(saved)
                val probe = RemoteHosts()
                val target = chooseLocation(activity, hosts, "local", probe, active, saved) ?: return@launch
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
