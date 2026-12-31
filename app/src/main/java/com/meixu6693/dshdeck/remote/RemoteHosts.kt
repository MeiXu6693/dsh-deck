package com.meixu6693.dshdeck.remote

import android.graphics.Bitmap
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateMapOf
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

private const val ORIGIN = "https://remote.deck.invalid"
internal const val CONTROLLER_PAGE = "$ORIGIN/index.html"
private const val MAX_CONTROLLER_MESSAGE = 5 * 1024 * 1024

internal class ControllerRegistration(val listenerInstalled: Boolean, handle: Closeable) : Closeable by handle

/** A single immutable, app-owned controller for both Web login and local directory reads. */
internal fun configureController(
    view: WebView, gone: () -> Unit,
    listener: Boolean = RemoteWebSupport.has(WebViewFeature.WEB_MESSAGE_LISTENER),
    receive: (String, (String) -> Unit) -> Unit,
): ControllerRegistration {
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
    var closed = false
    var listenerInstalled = false
    var channel: RemotePort? = null
    val controller = Closeable {
        closed = true
        channel?.close()
        channel = null
    }
    view.webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
            val path = request.url.toString()
            val name = when (path) {
                CONTROLLER_PAGE -> "index.html"
                "$ORIGIN/controller.js" -> "controller.js"
                "$ORIGIN/app.js" -> "app.js"
                else -> return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden",
                    emptyMap(), ByteArrayInputStream(ByteArray(0)))
            }
            return WebResourceResponse(if (name.endsWith(".js")) "application/javascript" else "text/html",
                "UTF-8", 200, "OK", mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff"),
                view.context.assets.open("remote/$name"))
        }
        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            channel?.close()
            channel = null
        }
        override fun onPageFinished(view: WebView, url: String) {
            if (closed || listenerInstalled || channel != null || url != CONTROLLER_PAGE || view.url != url) return
            lateinit var port: RemotePort
            port = RemotePort(view, CONTROLLER_PAGE, MAX_CONTROLLER_MESSAGE) { receive(it, port::send) }
            channel = port
            runCatching { port.connect(ORIGIN, "DeckRemote") }.onFailure { gone() }
        }
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            controller.close()
            gone()
            return true
        }
    }
    if (listener) {
        try {
            WebViewCompat.addWebMessageListener(view, "DeckRemote", setOf(ORIGIN)) { source, message, origin, main, reply ->
                if (closed || source !== view || !main || origin.toString().trimEnd('/') != ORIGIN ||
                    view.url != CONTROLLER_PAGE) return@addWebMessageListener
                val raw = runCatching { message.data }.getOrNull() ?: return@addWebMessageListener
                if (raw.length <= MAX_CONTROLLER_MESSAGE) receive(raw, reply::postMessage)
            }
            listenerInstalled = true
        } catch (_: UnsupportedOperationException) {
            // Some providers advertise a feature but cannot install it. Use the framework port.
        }
    }
    return ControllerRegistration(listenerInstalled, controller)
}

internal fun savedHostRows(state: JSONObject?): JSONArray {
    val rows = JSONArray()
    val seen = mutableSetOf<String>()
    for (kind in listOf("sites", "pairs", "hosts")) {
        val hosts = state?.optJSONArray(kind) ?: continue
        for (i in 0 until hosts.length()) {
            val row = hosts.optJSONObject(i) ?: continue
            val id = row.optString("deviceId")
            if (id.isBlank() || !seen.add(id)) continue
            rows.put(JSONObject().put("deviceId", id)
                .put("name", row.optString("alias").ifBlank { row.optString("name") })
                .put("paired", kind == "pairs").put("official", kind == "sites")
                .apply { if (kind == "sites") put("root", row.getString("root")) })
        }
    }
    return rows
}

/** Each sheet owns its results. Closing it cannot change a subsequent sheet. */
internal class RemoteHosts(private val requestId: String = UUID.randomUUID().toString()) {
    enum class Status { Checking, Online, Offline, Unknown, Gateway }
    private val status = mutableStateMapOf<String, Status>()
    private val done = CompletableDeferred<Unit>()
    fun state(id: String) = status[id] ?: Status.Checking

    fun receive(msg: JSONObject) {
        if (requestId != msg.optString("requestId") || done.isCompleted) return
        val rows = msg.getJSONArray("hosts")
        for (i in 0 until rows.length()) {
            val item = rows.getJSONObject(i)
            if (item.has("online")) status[item.getString("deviceId")] =
                if (item.getBoolean("online")) Status.Online else Status.Offline
        }
        if (msg.optBoolean("done")) done.complete(Unit)
    }

    suspend fun check(activity: ComponentActivity, rows: List<HostRow>, saved: JSONObject?) = coroutineScope {
        for (row in rows) if (row.address != null) launch {
            status[row.id] = withContext(Dispatchers.IO) {
                // An unauthenticated 401 is the official pairing page. Never send login
                // tokens during a presence check or follow the site to an external IdP.
                try {
                    val root = OfficialAddress(row.id, row.address).root
                    val request = Request.Builder().url(root).header("Cache-Control", "no-store").build()
                    http.newCall(request).execute().use {
                        when (it.code) {
                            200, 401 -> Status.Online
                            // Reaching a proxy does not say whether the saved browser login expired.
                            301, 302, 303, 307, 308 -> Status.Gateway
                            502, 503, 504 -> Status.Offline
                            else -> Status.Unknown
                        }
                    }
                } catch (_: javax.net.ssl.SSLException) { Status.Unknown }
                catch (_: java.io.IOException) { Status.Offline }
                catch (_: IllegalArgumentException) { Status.Unknown }
            }
        }
        if (rows.any { it.address == null }) {
            withTimeoutOrNull(6500L) {
                if (saved == null) done.await() else localDirectory(activity, saved)
            }
            for (row in rows) if (row.address == null && row.id !in status) status[row.id] = Status.Unknown
        }
    }

    // In local mode there is no remote Activity. Reuse the packaged SDK in
    // read-only directory mode, including its normal device-token refresh.
    private suspend fun localDirectory(activity: ComponentActivity, saved: JSONObject) = coroutineScope {
        val view = runCatching { WebView(activity) }.getOrNull() ?: return@coroutineScope
        val api = RemoteNetwork {}
        val store = RemoteStore(activity.applicationContext)
        var controller: Closeable? = null
        try {
            controller = configureController(view, { done.complete(Unit) }) { raw, reply ->
                if (!done.isCompleted) launch {
                    val message = runCatching { JSONObject(raw) }.getOrNull() ?: return@launch
                    val result = JSONObject().put("id", message.getLong("id"))
                    try {
                        val value: Any? = when (message.getString("op")) {
                            "load" -> JSONObject().put("probe", requestId).put("state", saved.toString())
                            "api" -> api.api(message)
                            "presence" -> receive(message)
                            "store" -> withContext(Dispatchers.IO) { store.save(message.getString("value")) }
                            else -> error("Unsupported probe")
                        }
                        result.put("value", if (value == null || value === Unit) JSONObject.NULL else value)
                    } catch (_: Exception) { result.put("error", true) }
                    if (!done.isCompleted) runCatching { reply(result.toString()) }
                }
            }
            view.loadUrl(CONTROLLER_PAGE)
            done.await()
        } finally {
            done.complete(Unit)
            api.destroy()
            controller?.close()
            view.destroy()
        }
    }

    companion object {
        private val http by lazy { OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false)
            .connectTimeout(1800, TimeUnit.MILLISECONDS).callTimeout(5, TimeUnit.SECONDS).build() }
    }
}
