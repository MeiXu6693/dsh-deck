package com.meixu6693.dshdeck.remote

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.os.CountDownTimer
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.animationsOff
import com.meixu6693.dshdeck.ui.theme.appearanceDark
import com.meixu6693.dshdeck.ui.theme.systemBarsFor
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
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import com.meixu6693.dshdeck.setup.ui.ChannelSetup

/** Dedicated packaged client. Neither a host page nor the OAuth browser gets this port. */
class RemoteActivity : ComponentActivity() {
    private val store by lazy { RemoteStore(applicationContext) }
    private val phone by lazy { RemotePhone(this) }
    private val sessionOwner = Any()
    private val network = RemoteNetwork {
        WebShellKeepAliveService.disconnected(sessionOwner)
        phone.close()
    }
    private var pickOnResume = false
    private var locationBusy = false
    private val requestNotification = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && network.connected) WebShellKeepAliveService.start(this)
    }
    private var setup by mutableStateOf<RemoteSetup?>(RemoteSetup())
    private var web: WebView? = null
    private var prompt: AlertDialog? = null
    private var promptOwner: Pair<String?, String?>? = null
    private var leaving = false

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLanguage.wrap(newBase))

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            AlertDialog.Builder(this).setMessage(R.string.remote_unsupported)
                .setPositiveButton(R.string.remote_local) { _, _ -> local() }
                .setOnCancelListener { finish() }.show()
            return
        }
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
                finish()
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
            DeckTheme(dark = dark, reduceMotion = animationsOff(this@RemoteActivity)) {
                val screen = setup
                val colors = DeckTheme.colors
                Box(Modifier.fillMaxSize()) {
                    // Keep a single client alive across login, phone setup and the eventual session.
                    AndroidView(factory = { view }, modifier = Modifier.fillMaxSize()
                        .windowInsetsPadding(WindowInsets.safeDrawing), update = {
                        it.setBackgroundColor(colors.bg.toArgb())
                        it.alpha = if (screen == null) 1f else 0f
                        it.importantForAccessibility = if (screen == null) android.view.View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                            else android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    })
                    if (screen != null) RemoteSetupScreen(screen, ::openBrowser) { local(skipped = true) }
                }
                LaunchedEffect(colors, screen == null) {
                    if (screen != null) return@LaunchedEffect
                    fun css(value: Color) = "#%06x".format(value.toArgb() and 0xffffff)
                    val theme = mapOf("bg" to colors.bg, "surface" to colors.surface, "ink" to colors.ink,
                        "muted" to colors.ink2, "line" to colors.hair, "accent" to colors.accent,
                        "on-accent" to colors.onAccent, "tint" to colors.accentSoft, "alert" to colors.bad)
                    val styles = theme.entries.joinToString(";") { (key, color) ->
                        "document.documentElement.style.setProperty('--$key','${css(color)}')"
                    }
                    view.evaluateJavascript(styles, null)
                }
            }
        }
        view.loadUrl(PAGE)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == WebShellKeepAliveService.PICK_LOCATION) pickOnResume = true
    }

    override fun onPostResume() {
        super.onPostResume()
        if (pickOnResume && !leaving) {
            pickOnResume = false
            web?.evaluateJavascript("window.dispatchEvent(new Event('deck-location'))", null)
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
            } catch (_: Exception) {
                result.put("error", true)
            }
            emit(result)
        }
    }

    private suspend fun dispatch(op: String, msg: JSONObject): Any? = when (op) {
        "api" -> network.api(msg)
        "foreground" -> lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        "setup" -> {
            val kind = msg.getString("kind")
            val next = if (kind == "chat") null else RemoteSetup(msg)
            setup?.result?.complete(null)
            setup = next
            if (kind in setOf("login", "oauth", "phone", "hosts", "origin", "verifyHost", "pairCode", "pairWait")) next?.result?.await() else null
        }
        "skip" -> local(skipped = true)
        "signedIn" -> rememberMode(this, true)
        "load" -> withContext(Dispatchers.IO) {
            JSONObject().put("state", store.load()).put("target", intent.getStringExtra(TARGET))
                .put("fromLocal", intent.getBooleanExtra(FROM_LOCAL, false))
                .put("picker", intent.action == WebShellKeepAliveService.PICK_LOCATION)
        }
        "connected" -> announce(msg.getString("name"))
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
            val ok = confirm(getString(R.string.remote_connect, label(msg.getString("host"))),
                getString(R.string.remote_risk, msg.getString("fingerprint")),
                automatic = msg.optBoolean("automatic"))
            if (ok) network.authorize(msg.getString("gateway"))
            ok
        }
        "disconnect" -> network.disconnect()
        "permissions" -> startActivity(SetupPermissionsActivity.intent(this, phoneSetup = true))
        "phone.open" -> { require(network.connected); phone.open(msg) }
        "phone.rpc" -> { require(network.connected); phone.rpc(msg) }
        "phone.handoff" -> { require(network.connected); phone.handoff(msg) }
        "phone.cancel" -> phone.cancel(msg)
        "phone.close" -> phone.close(msg.getString("handle"))
        "switch.confirm" -> confirm(getString(R.string.remote_switch), getString(R.string.remote_kept))
        "local" -> local()
        else -> error("Invalid request")
    }

    internal fun label(name: String) = name.replace(Regex("[\\p{Cc}\\p{Cf}]"), "").take(64)

    internal suspend fun confirm(title: String, detail: String, owner: String? = null, id: String? = null, automatic: Boolean = false): Boolean {
        if (prompt != null || leaving || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return false
        return suspendCancellableCoroutine { waiter ->
            var accepted = false
            var countdown: CountDownTimer? = null
            promptOwner = owner to id
            val dialog = AlertDialog.Builder(this).setTitle(title).setMessage(detail)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok) { _, _ -> accepted = true }
                .setOnDismissListener {
                    countdown?.cancel()
                    prompt = null
                    promptOwner = null
                    if (waiter.isActive) waiter.resume(accepted && !leaving)
                }.create()
            prompt = dialog
            waiter.invokeOnCancellation { runOnUiThread { dialog.dismiss() } }
            dialog.show()
            dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            if (automatic) {
                countdown = object : CountDownTimer(5000L, 250L) {
                    override fun onTick(left: Long) {
                        dialog.getButton(AlertDialog.BUTTON_POSITIVE).text =
                            getString(R.string.remote_reconnect, (left + 999) / 1000)
                    }
                    override fun onFinish() {
                        accepted = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                            dialog.isShowing && dialog.window?.decorView?.hasWindowFocus() == true
                        dialog.dismiss()
                    }
                }.start()
            }
        }
    }

    internal fun cancelPrompt(owner: String, id: String? = null) {
        if (promptOwner?.first == owner && (id == null || promptOwner?.second == id)) prompt?.dismiss()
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
        if (skipped) rememberMode(this, false)
        if (intent.getBooleanExtra(FROM_SETUP, false) && !ChannelSetup(this).completed) {
            rememberMode(this, false)
            finish()
            return
        }
        if (intent.getBooleanExtra(FROM_LOCAL, false) && ChannelSetup(this).completed) {
            rememberMode(this, false)
        } else startActivity(Intent(this, MainActivity::class.java).apply { if (!skipped) action = ACTION_LOCAL })
        finish()
    }

    private fun stopClient() {
        if (leaving) return
        leaving = true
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
                val target = chooseLocation(activity, hosts, "local", saved?.has("credentials") == true) ?: return@launch
                if (!active() || target == "local") return@launch
                activity.startActivity(Intent(activity, RemoteActivity::class.java)
                    .putExtra(FROM_LOCAL, true).putExtra(TARGET, target))
            }
        }

        /** Both shells use this picker. Directory entries are hints only, never trust records. */
        private suspend fun chooseLocation(
            activity: ComponentActivity, hosts: JSONArray, current: String, signedIn: Boolean = true,
        ): String? {
            if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return null
            return suspendCancellableCoroutine { waiter ->
                val dialog = AlertDialog.Builder(activity).create()
                val content = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                val dp = activity.resources.displayMetrics.density
                var choice: String? = null
                fun row(label: String, id: String?, hint: String = "", enabled: Boolean = true) {
                    val text = TextView(dialog.context).apply {
                        val safe = label.replace(Regex("[\\p{Cc}\\p{Cf}]"), "").take(64)
                        this.text = listOf(safe, hint, if (id == current) "✓" else "")
                            .filter { it.isNotBlank() }.joinToString("    ")
                        textSize = if (id == null) 20f else 17f
                        gravity = Gravity.CENTER_VERTICAL
                        minHeight = (56 * dp).toInt()
                        setPadding((23 * dp).toInt(), 0, (23 * dp).toInt(), 0)
                        if (id == null || id == current) setTypeface(typeface, android.graphics.Typeface.BOLD)
                        if (!enabled) alpha = .48f
                        if (id != null && enabled) setOnClickListener {
                            choice = if (id == current || id == "cancel") null else id
                            dialog.dismiss()
                        }
                    }
                    content.addView(text)
                }
                row(activity.getString(R.string.remote_locations), null)
                row(activity.getString(R.string.remote_local), "local",
                    if (current == "local" || ChannelSetup(activity).completed) "" else activity.getString(R.string.remote_required))
                for (i in 0 until hosts.length()) {
                    val item = hosts.optJSONObject(i) ?: continue
                    val id = item.optString("deviceId")
                    if (id.isBlank() || id in setOf("local", "cancel", "directory")) continue
                    val online = item.optBoolean("online") || current == id
                    row(item.optString("name"), id, if (online) "" else activity.getString(R.string.remote_offline), online)
                }
                if (current == "local") row(activity.getString(
                    if (signedIn) R.string.remote_refresh else R.string.remote_sign_in), "directory")
                row(activity.getString(android.R.string.cancel), "cancel")
                dialog.setView(ScrollView(activity).apply { addView(content) })
                dialog.setOnDismissListener { if (waiter.isActive) waiter.resume(choice) }
                waiter.invokeOnCancellation { activity.runOnUiThread { dialog.dismiss() } }
                dialog.show()
                dialog.window?.apply {
                    setGravity(Gravity.BOTTOM)
                    setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
                    addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
        }

        internal fun preferred(context: Context) =
            context.getSharedPreferences("deck-entry", MODE_PRIVATE).getBoolean("remote", false)
        internal fun rememberMode(context: Context, remote: Boolean) {
            context.getSharedPreferences("deck-entry", MODE_PRIVATE).edit().putBoolean("remote", remote).apply()
        }
    }
}
