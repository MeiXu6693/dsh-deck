package com.meixu6693.dshdeck.remote

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.withTimeoutOrNull
import com.meixu6693.dshdeck.webshell.BrowserEngine
import com.meixu6693.dshdeck.webshell.DshPage
import com.meixu6693.dshdeck.webshell.WebEntry
import com.meixu6693.dshdeck.webshell.WebViewProblem
import com.meixu6693.dshdeck.webshell.WebViewStartup
import com.meixu6693.dshdeck.webshell.configureWebViewDebugging
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.webkit.WebViewFeature
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.webshell.WebShellKeepAliveService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import android.content.ContextWrapper
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.view.ViewGroup
import com.meixu6693.dshdeck.cap.phone.PhoneServices
import com.meixu6693.dshdeck.harness.PhoneControlSettings
import com.meixu6693.dshdeck.harness.DeckLog
import com.meixu6693.dshdeck.cap.phone.a11y.ScreenAccessibility
import com.meixu6693.dshdeck.remote.RemoteActivity.Companion.FROM_LOCAL
import com.meixu6693.dshdeck.remote.RemoteActivity.Companion.FROM_SETUP
import com.meixu6693.dshdeck.remote.RemoteActivity.Companion.MANAGE
import com.meixu6693.dshdeck.remote.RemoteActivity.Companion.TARGET
import com.meixu6693.dshdeck.remote.RemoteActivity.Companion.rememberMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/** One main-thread owner for the packaged controller, validated page and phone lease.
 * Only the currently attached window may present dialogs or launch Android UI. */
internal class RemoteConnection private constructor(context: Context, private val entry: Intent) :
    ContextWrapper(context.applicationContext) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    var ui: RemoteActivity? = null
        private set
    private var windowStopped = false
    val foreground get() = ui?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true
    private val prefs = getSharedPreferences("deck-entry", MODE_PRIVATE)
    private val store = RemoteStore(applicationContext)
    private val phone by lazy { RemotePhone(this) }
    private val sessionOwner = Any()
    private val network = RemoteNetwork { lastSocketLost ->
        dropWeb(interrupted = lastSocketLost)
        if (!leaving && selectedBinding != null) {
            WebShellKeepAliveService.reconnecting(this, sessionOwner, selectedName)
        } else WebShellKeepAliveService.disconnected(sessionOwner)
    }
    var page by mutableStateOf<RemoteDshWeb?>(null)
        private set
    private val integrated by lazy { controller?.listenerInstalled == true && RemoteWebSupport.integrated() }
    private var browser: RemoteBrowserSession? = null
    val connected get() = network.connected || page?.official?.authenticated == true
    private val developerChannel get() = packageName == com.meixu6693.dshdeck.about.AppUpdateChannelRule.DEV_PACKAGE
    var settingsOpen by mutableStateOf(false)
    internal var controlling by mutableStateOf(false)
        private set
    internal var selectedBinding: String? = null
        private set
    private var selectedName = ""
    private var confirmedAutomatic = false
    private var confirmedBinding: String? = null
    private var directoryProbe by mutableStateOf<RemoteHosts?>(null)
    private val locationBusy get() = directoryProbe != null
    var setup by mutableStateOf<RemoteSetup?>(RemoteSetup())
        private set
    var web: DshPage? = null
        private set
    private var controller: ControllerRegistration? = null
    private var startup: Job? = null
    private val controllerStartup = WebViewStartup(scope, WebEntry.Controller)
    private var keepHost: RemoteKeepAliveHost? = null
    var controllerHosted = false
        private set
    var prompt by mutableStateOf<RemotePrompt?>(null)
        private set
    var guide by mutableStateOf<String?>(null)
    private var leaving = false

    // Only the native notification can request the extra action. Never take it from a web message.
    private var openPicker = false
    private var wakeRetry: CompletableDeferred<Unit>? = null

    private fun start() {
        val view = DshPage(applicationContext)
        if (BrowserEngine.framework(view) != null) {
            configureWebViewDebugging()
        }
        web = view
        controllerStartup.reset(CONTROLLER_PAGE.removeSuffix("index.html"))
        view.webChromeClient = controllerStartup.chromeClient()
        controller = configureController(view, gone = { lostController() }) { raw, reply ->
            if (!leaving && web === view) receive(raw, reply)
        }
        if (!integrated) {
            DeckLog.event("remote browser listener=${controller?.listenerInstalled} " +
                "profile=${RemoteWebSupport.has(WebViewFeature.MULTI_PROFILE)} " +
                "documentStart=${RemoteWebSupport.has(WebViewFeature.DOCUMENT_START_SCRIPT)}")
        }
        val host = runCatching { RemoteKeepAliveHost(applicationContext) }
            .onFailure { Log.w("DeckRemote", "remote keepalive display unavailable", it) }
            .getOrNull()
        if (host != null && host.attach(view)) {
            keepHost = host
            controllerHosted = true
        } else host?.close()
        scope.launch {
            val services = PhoneServices.of(applicationContext)
            val settings = PhoneControlSettings.get(applicationContext)
            var previous: Pair<ScreenAccessibility, com.meixu6693.dshdeck.shell.IDeckShell?>? = null
            combine(ScreenAccessibility.instance, services.hub.shell, settings.terminal) { access, shell, mode ->
                val ready = access?.let { it to shell?.takeIf { helper -> helper.asBinder().isBinderAlive } }
                ready to (mode == "helper" || mode == "root")
            }.distinctUntilChanged().collect { (ready, terminal) ->
                // A previously usable phone lease must never survive a helper or
                // service replacement. An arriving helper may belong to an in-flight
                // terminal/open, so keep that stream while it verifies the UID.
                val replaced = previous?.let { old ->
                    old.first !== ready?.first || (old.second != null && old.second !== ready?.second)
                } == true
                previous = ready
                if (page != null) {
                    val available = settings.webTools().isNotEmpty() || terminal
                    if (replaced || !available) revokePhone()
                    if (available) action("phoneReady")
                    page?.deviceSettings?.refresh()
                }
            }
        }
        // The first request is local. Do not leave the spinner up indefinitely
        // if this provider cannot start the bundled client at all.
        startup = scope.launch {
            delay(15_000L)
            if (!leaving && web === view) lostController()
        }
        view.loadUrl(CONTROLLER_PAGE)
    }

    fun attach(activity: RemoteActivity) {
        if (ui === activity) return
        ui?.let { detach(it, replacing = true) }
        ui = activity
        windowStopped = false
        page?.present(activity)
    }

    fun windowVisible(activity: RemoteActivity, visible: Boolean) {
        if (ui !== activity || leaving) return
        windowStopped = !visible
        if (visible) page?.resumeWindow() else page?.park(keepHost, keepWindow = true)
    }

    fun detach(activity: RemoteActivity, replacing: Boolean = false) {
        if (ui !== activity) return
        prompt?.dismiss()
        page?.let {
            activity.files.cancel(it)
            activity.devicePanel.detach(it.view)
            it.park(keepHost)
        }
        if (!controllerHosted) web?.let { (it.parent as? ViewGroup)?.removeView(it) }
        ui = null
        // An abandoned sign-in or picker has no background work to do.
        if (!replacing && !activity.isChangingConfigurations && selectedBinding == null &&
            !prefs.getBoolean("restoreRemote", false)) close()
    }

    fun requestLocation(activity: RemoteActivity) {
        if (ui !== activity || leaving || locationBusy) return
        activity.clearRecovery()
        openPicker = true
        maybePickLocation()
    }

    fun resume(activity: RemoteActivity) {
        if (ui !== activity || leaving) return
        // Opening the notification during backoff should show the picker before another retry starts.
        if (!openPicker) wakeRetry?.complete(Unit)
        // Role changes happen in Android settings, outside the helper flows.
        if (page != null) {
            if (phoneServiceReady(this) || PhoneControlSettings.get(this).terminal.value != "off") {
                refreshPhone()
            } else revokePhone()
        }
        page?.deviceSettings?.refresh()
        if (connected && setup == null) activity.askNotification()
        if (WebShellKeepAliveService.hosting) WebShellKeepAliveService.refreshNotification(this)
        else if (connected || selectedBinding != null || setup?.kind == "retry") WebShellKeepAliveService.start(this)
        page?.resumeVisible()
        maybePickLocation()
    }

    private fun maybePickLocation() {
        if (!openPicker || !foreground || leaving || locationBusy || prompt != null) return
        val activity = ui ?: return
        // Keep the request across pauses, host setup and window replacement.
        // Only the native locations handler consumes it.
        activity.window.decorView.post {
            if (ui !== activity || !openPicker || !foreground || leaving || locationBusy ||
                prompt != null || setup?.kind !in setOf(null, "retry", "hosts")) return@post
            settingsOpen = false
            guide = null
            if (setup?.kind == "retry") action("recovery", "manage")
            else action("location")
        }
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

    internal fun phoneBinding(legacySession: String?): Boolean {
        val owner = page ?: return false
        if (leaving || selectedBinding == null || !connected || !owner.controls) return false
        return if (owner.hostPhone) legacySession == null else legacySession != null && owner.session == legacySession
    }

    internal fun bindHostPhone(owner: RemoteDshWeb) {
        if (page !== owner || !owner.controls || !owner.hostPhone || leaving) return
        // A plugin reload can upgrade an already bound legacy channel.
        revokePhone()
        action("phoneHost")
    }

    internal fun ownsHandoff(candidate: RemoteDshWeb, wire: String, callId: String) =
        activeWeb(candidate) && candidate.controls && phone.ownsHandoff(wire, callId)

    internal fun toast(message: String) {
        if (!leaving && foreground && message.isNotBlank()) android.widget.Toast.makeText(this,
            message.take(150), android.widget.Toast.LENGTH_LONG).show()
    }

    internal fun refreshPhone() = action("phoneReady")
    internal fun pluginReady() = action("pluginReady")
    internal fun checkHostPlugin(job: String) = action("checkPlugin", job)
    internal fun updatePlugin(job: String) = action("update", job)

    fun action(command: String, session: String = "") {
        if (leaving) return
        if (command == "disconnect" || command == "recovery" && session == "disconnect") {
            // A process loss before the JS acknowledgement must not undo a disconnect.
            clearSelection()
        }
        val data = JSONObject().put("command", command).put("session", session)
        web?.let { BrowserEngine.controllerAction(it, data) }
    }

    internal fun revokePhone() {
        phone.close()
        controlling = false
        action("revoke")
        page?.deviceSettings?.refresh()
    }

    private fun dropWeb(interrupted: Boolean = false) {
        val visit = browser
        browser = null
        visit?.close()
        val old = page
        val preview = interrupted && foreground && old != null && old.canPreview && ownsWeb(old) &&
            selectedBinding != null && !locationBusy && prompt == null && !settingsOpen && guide == null
        page = null
        guide = null
        settingsOpen = false
        revokePhone()
        if (preview) ui?.previewRecovery(old.view)
        old?.destroy()
    }

    private suspend fun openWeb(msg: JSONObject): Any {
        require(!leaving && page == null && browser == null)
        val url = msg.getString("url")
        val address = if (msg.optBoolean("official")) {
            val address = OfficialAddress(msg.getString("deviceId"), url)
            val binding = msg.getString("binding")
            val fields = JSONArray(binding)
            require(!network.connected && binding == selectedBinding && fields.length() == 3 &&
                fields.getString(0) == "web" && fields.getString(1) == address.id && fields.getString(2) == url)
            address
        } else { require(network.connected); null }
        if (!integrated) {
            val window = ui?.takeIf { foreground } ?: return "cancel"
            val newSite = address?.id?.takeIf { msg.optBoolean("fresh") }
            val visit = RemoteBrowserSession {
                // A first visit can outlive the main window. Save the verified
                // site while it is open, even if Android later kills the app.
                if (newSite != null) action("browserReady", newSite)
                WebShellKeepAliveService.connected(this, sessionOwner, selectedName)
            }
            browser = visit
            return try {
                visit.open(window, msg, address)
            } catch (_: android.content.ActivityNotFoundException) {
                "profile"
            } finally {
                if (browser === visit) browser = null
            }
        }
        val direct = address?.let {
            if (it.id in pendingDeletes()) forgetProfile(it.id)
            OfficialDsh(it, msg.getString("binding"), msg.optBoolean("fresh"), developerChannel, keepHost)
        }
        val next = RemoteDshWeb(this, url, label(msg.getString("name")),
            msg.optBoolean("controls"), direct, msg.optString("resume"), confirmedAutomatic, failed = {
                if (page === it) {
                    dropWeb()
                    action("failed")
                }
            }, changed = { session ->
                val current = page
                if (current?.hostPhone == true) {
                    // Navigating in the DSH UI only updates the next resume target.
                    if (session != null) action("resumeSession", session)
                } else if (current != null) {
                    revokePhone()
                    if (session == null) {
                        action("sessionClosed")
                    } else {
                        action("session", session)
                    }
                }
            }, picker = {
                if (page != null && foreground) action("location")
            }, settings = {
                if (page != null && foreground) settingsOpen = true
            })
        var success = false
        try {
            page = next
            next.open(msg.optString("browserGrant"), msg.optLong("expiresAt"), msg.optString("ticket"), msg.optString("token"))
            ui?.let {
                next.present(it)
                if (windowStopped) next.park(keepHost, keepWindow = true)
            } ?: next.park(keepHost)
            // Background rendering is throttled. Count active waiting time,
            // while still bounding an abandoned navigation in wall-clock time.
            success = withTimeoutOrNull(if (direct == null) 180000L else 900000L) {
                var remaining = 45000L
                while (!next.ready.isCompleted && remaining > 0 && page === next && (direct != null || connected)) {
                    val rendering = foreground || controllerHosted
                    val done = withTimeoutOrNull(500L) { next.ready.await() }
                    if (done != null) return@withTimeoutOrNull done
                    if (rendering && direct?.waiting != true) remaining -= 500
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
        ui?.askNotification()
    }

    private fun receive(raw: String, reply: (String) -> Unit) {
        val msg = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val id = msg.optLong("id", -1)
        if (id < 1) return
        val op = msg.optString("op")
        // Receiving load alone doesn't mean the client received our reply.
        // Keep the startup deadline until it advances past the local handshake.
        if (startup != null && op != "load") {
            startup?.cancel()
            startup = null
            controllerStartup.reset()
        }
        fun emit(data: JSONObject) {
            if (web != null && !leaving) runCatching { reply(data.toString()) }
                .onFailure { lostController() }
        }
        if (op.startsWith("socket.")) {
            runCatching { network.socket(msg, ::emit) }.onFailure {
                emit(JSONObject().put("id", id).put("event", "close").put("error", true).put("code", 1006))
            }
            return
        }
        scope.launch {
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
        if (RemoteActivity.preferred(this)) {
            WebShellKeepAliveService.reconnecting(this, sessionOwner, name)
        }
        maybePickLocation()
        val connectivity = getSystemService(ConnectivityManager::class.java)
        val before = connectivity.activeNetwork
        val validated = NetworkCapabilities.NET_CAPABILITY_VALIDATED
        val wasOffline = before?.let { connectivity.getNetworkCapabilities(it) }?.hasCapability(validated) == false
        val wake = CompletableDeferred<Unit>()
        wakeRetry?.complete(Unit)
        wakeRetry = wake
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var offline = wasOffline

            override fun onAvailable(network: Network) {
                if (network != before) wake.complete(Unit)
            }

            override fun onLost(network: Network) {
                if (network == before) offline = true
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                if (network != before) return
                val online = capabilities.hasCapability(validated)
                if (offline && online) wake.complete(Unit)
                offline = !online
            }
        }
        val registered = runCatching { connectivity.registerDefaultNetworkCallback(callback) }.isSuccess
        try {
            // Wait indefinitely only if both snapshots are offline. A default
            // lost before registration can return with the same Network and
            // look exactly like the initial callback. Keep the timer in that case.
            if (registered && before == null && connectivity.activeNetwork == null) {
                wake.await()
            } else {
                val delayMs = if (msg.optBoolean("fast")) kotlin.random.Random.nextLong(250L, 501L)
                    else msg.optInt("seconds").coerceIn(1, 30) * 1000L
                withTimeoutOrNull(delayMs) { wake.await() }
            }
        } finally {
            if (registered) runCatching { connectivity.unregisterNetworkCallback(callback) }
            if (wakeRetry === wake) wakeRetry = null
        }
        return "again"
    }

    private fun clearSelection() {
        ui?.clearRecovery()
        if (prefs.getBoolean("restoreRemote", true)) prefs.edit().putBoolean("restoreRemote", false).commit()
        selectedBinding = null
        selectedName = ""
        confirmedBinding = null
        revokePhone()
        WebShellKeepAliveService.disconnected(sessionOwner)
    }

    private fun pendingDeletes() = prefs.getStringSet("forgottenProfiles", emptySet()).orEmpty()

    // A change of provider can make a previously saved profile inaccessible.
    // Remember the opaque ID only. Never reopen that profile before clearing it.
    private suspend fun forgetProfile(id: String) {
        OfficialAddress.profileFor(id)
        check(prefs.edit().putStringSet("forgottenProfiles", pendingDeletes() + id).commit())
        if (RemoteWebSupport.has(WebViewFeature.MULTI_PROFILE)) {
            OfficialDsh.forget(id)
            prefs.edit().putStringSet("forgottenProfiles", pendingDeletes() - id).apply()
        }
    }

    private suspend fun dispatch(op: String, msg: JSONObject): Any? = when (op) {
        "api" -> network.api(msg)
        "online" -> connected && page != null
        "retry" -> waitForRetry(msg)
        "foreground" -> foreground
        "setup" -> {
            val kind = msg.getString("kind")
            if (kind == "web") require(page != null && connected)
            if ((kind == "login" || kind == "scanner") && page != null) revokePhone()
            val next = if (kind == "web") null else RemoteSetup(msg)
            ui?.clearRecovery()
            setup?.result?.complete(null)
            setup = next
            if (next == null) page?.deviceSettings?.refresh()
            maybePickLocation()
            if (kind in setOf("hosts", "login", "scanner") && selectedBinding == null) {
                WebShellKeepAliveService.disconnected(sessionOwner)
            }
            if (kind in setOf("login", "oauth", "hosts", "scanner", "origin", "verifyHost", "pairCode", "pairWait")) next?.result?.await() else null
        }
        "skip" -> local(skipped = true)
        "signedIn" -> if (!entry.getBooleanExtra(FROM_LOCAL, false)) rememberMode(this, true) else Unit
        "load" -> {
            val state = withContext(Dispatchers.IO) { store.load() }
            if (integrated) {
                for (id in pendingDeletes()) runCatching { forgetProfile(id) }
            }
            JSONObject().put("state", state)
                .put("background", ui == null).put("target", entry.getStringExtra(TARGET))
                .put("fromLocal", entry.getBooleanExtra(FROM_LOCAL, false))
                .put("manage", entry.getStringExtra(MANAGE)?.let { JSONObject(it) })
                .put("fromSetup", entry.getBooleanExtra(FROM_SETUP, false))
                .put("picker", false)
                .put("browserOnly", !integrated)
                .put("disconnected", !integrated || !prefs.getBoolean("restoreRemote", true))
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
        "locations" -> if (!foreground || locationBusy || prompt != null) null else {
            val fromNotification = openPicker
            openPicker = false
            val hosts = RemoteHosts(msg.getString("requestId"))
            directoryProbe = hosts
            try {
                ui?.let { window ->
                    val choice = window.lifecycleScope.async {
                        chooseLocation(window, msg.getJSONArray("hosts"), msg.getString("current"), hosts,
                            fromNotification = fromNotification)
                    }
                    try { choice.await().takeIf { ui === window } }
                    catch (_: kotlinx.coroutines.CancellationException) { null }
                    finally { choice.cancel() }
                }
            }
            finally { directoryProbe = null }
        }
        "presence" -> directoryProbe?.receive(msg)
        "returnLocal" -> local()
        "store" -> {
            val snapshot = msg.getString("value")
            val selection = selectedBinding
            withContext(Dispatchers.IO) { store.save(snapshot) }
            if (integrated && selection != null && selectedBinding == selection && !leaving && !prefs.getBoolean("restoreRemote", false)) {
                val last = JSONObject(snapshot).optJSONObject("last")
                val fields = JSONArray(selection)
                val id = fields.getString(if (fields.getString(0) == "web") 1 else 0)
                if (last?.optString("deviceId") == id) prefs.edit().putBoolean("restoreRemote", true).apply()
            }
            Unit
        }
        "logout" -> confirm(getString(R.string.remote_forget), getString(R.string.remote_forget_detail))
        "connect" -> {
            val binding = msg.getString("binding")
            // Accept automatic recovery only for the exact saved membership and pin.
            val continuing = integrated && msg.optBoolean("automatic") && (selectedBinding == binding ||
                selectedBinding == null && withContext(Dispatchers.IO) { store.matches(binding) })
            val detail = if (msg.has("address")) {
                val fields = JSONArray(binding)
                val mount = OfficialAddress(fields.getString(1), msg.getString("address"))
                require(fields.getString(0) == "web" && fields.getString(2) == mount.root.toString())
                getString(if (integrated) R.string.remote_official_risk else R.string.remote_browser_official,
                    mount.root.toString())
            } else getString(if (integrated) R.string.remote_risk else R.string.remote_browser_relay,
                msg.getString("fingerprint"))
            val ok = continuing || confirm(getString(R.string.remote_connect, label(msg.getString("host"))),
                if (integrated) detail else detail + "\n\n" + getString(R.string.remote_browser_limits),
                connect = true)
            confirmedAutomatic = continuing
            confirmedBinding = if (ok) binding else null
            if (!ok && !foreground) "background" else ok
        }
        "selection.clear" -> clearSelection()
        "select" -> {
            val binding = msg.getString("binding")
            require(binding == confirmedBinding)
            confirmedBinding = null
            if (binding != selectedBinding) {
                ui?.clearRecovery()
                revokePhone()
            }
            if (!integrated || selectedBinding != binding && !confirmedAutomatic) {
                prefs.edit().putBoolean("restoreRemote", false).apply()
            }
            rememberMode(this, true)
            selectedBinding = binding
            selectedName = label(msg.getString("name"))
            WebShellKeepAliveService.reconnecting(this, sessionOwner, selectedName)
        }
        "authorize" -> {
            require(selectedBinding == msg.getString("binding"))
            network.authorize(msg.getString("gateway"))
        }
        "web.supported" -> integrated || RemoteBrowserSession.available(this)
        "web.open" -> openWeb(msg)
        "web.close" -> dropWeb(interrupted = msg.optBoolean("interrupted"))
        "official.forget" -> {
            val id = msg.getString("siteId")
            require(browser == null && page?.official?.address?.id != id)
            withContext(Dispatchers.IO) { RemoteBrowserProfiles(applicationContext).forget(id) }
            forgetProfile(id)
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
        "disconnect" -> {
            // The controller has invalidated the previous attempt. Release
            // its network callback even if the device stays offline.
            wakeRetry?.complete(Unit)
            network.disconnect()
        }
        "bundle" -> bundle(msg)
        "plugin.checked" -> page?.checked(msg)
        "phone.open" -> {
            val current = requireNotNull(page)
            require(activeWeb(current) && current.controls)
            phone.open(msg)
        }
        "phone.state" -> {
            if (phone.superseded(msg.optString("handle"))) false else {
                controlling = page != null && phone.owns(msg.optString("handle")) && msg.optBoolean("active")
                page?.deviceSettings?.refresh()
                val step = msg.optString("setup")
                if (page != null && step in setOf("grant", "upgrade")) guide = step
                else toast(msg.optString("reason"))
            }
        }
        "phone.rpc" -> { require(connected); phone.rpc(msg) }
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
        if (prompt != null || locationBusy || leaving || !foreground) return false
        val next = RemotePrompt(title, detail, connect)
        prompt = next
        return try {
            next.answer.await() && !leaving && foreground
        } finally {
            if (prompt === next) {
                prompt = null
                maybePickLocation()
            }
        }
    }

    fun local(skipped: Boolean = false) {
        if (leaving) return
        val activity = ui
        close()
        if (activity != null) activity.returnLocal(skipped)
        else rememberMode(this, false)
    }

    private fun lostController() {
        if (leaving) return
        val window = ui
        val recover = prefs.getBoolean("restoreRemote", false)
        close()
        val now = android.os.SystemClock.elapsedRealtime()
        if (startup != null || now - lastLoss < 30_000L) {
            val issue = controllerStartup.failed(WebViewProblem.Stage.Controller)
            window?.controllerUnavailable(issue)
            return
        }
        lastLoss = now
        if (window != null) window.recreate()
        else if (recover) restore(applicationContext)
    }

    private fun close() {
        if (leaving) return
        leaving = true
        if (instance === this) instance = null
        controller?.close()
        controller = null
        scope.cancel()
        setup?.result?.complete(null)
        prompt?.dismiss()
        network.destroy() // disconnect also drops the page, its phone lease and notification
        ui = null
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
    }

    companion object {
        private var instance: RemoteConnection? = null
        private var lastLoss = -30_000L

        fun obtain(context: Context, intent: Intent): RemoteConnection {
            instance?.let { return it }
            val client = RemoteConnection(context, Intent(intent))
            instance = client
            try { client.start() } catch (e: Exception) {
                client.close()
                throw e
            } catch (e: LinkageError) {
                client.close()
                throw e
            }
            return client
        }

        fun restore(context: Context) {
            if (!com.meixu6693.dshdeck.webshell.DeckRecovery.eligible(context) ||
                instance != null || !RemoteActivity.preferred(context) ||
                !RemoteWebSupport.integrated()) return
            runCatching {
                val client = obtain(context, Intent())
                WebShellKeepAliveService.reconnecting(context, client.sessionOwner,
                    context.getString(R.string.remote_locations))
            }.onFailure { Log.w("DeckRemote", "Background connection unavailable: " + it.javaClass.simpleName) }
        }

        fun shutdown() { instance?.close() }
    }
}
