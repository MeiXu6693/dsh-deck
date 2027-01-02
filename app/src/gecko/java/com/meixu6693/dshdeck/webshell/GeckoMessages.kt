package com.meixu6693.dshdeck.webshell

import android.net.Uri
import android.webkit.ConsoleMessage
import android.webkit.ValueCallback
import android.webkit.WebResourceResponse
import androidx.webkit.ScriptHandler
import androidx.webkit.WebMessageCompat
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtension.MessageSender
import org.mozilla.geckoview.WebExtension.Port

internal fun interface PageReply { fun postMessage(value: String) }
private typealias Listener = (DshPage, WebMessageCompat, Uri, Boolean, PageReply) -> Unit

internal object PageApi {
    fun setProfile(view: DshPage, name: String) {
        check(view.session == null && view.profile == null)
        view.profile = name
    }
    fun addDocumentStartJavaScript(view: DshPage, script: String, origins: Set<String>): ScriptHandler {
        val key = Any()
        view.messages.scripts[key] = origins to script
        return ScriptHandler { view.messages.scripts.remove(key) }
    }
    fun addWebMessageListener(view: DshPage, name: String, origins: Set<String>, listener: Listener) {
        require("*" !in origins)
        view.messages.listeners[name] = origins to listener
    }
    fun removeWebMessageListener(view: DshPage, name: String) { view.messages.listeners.remove(name) }
}

/** One native port per top-level document. The extension cannot ask Android to evaluate code. */
internal class GeckoMessages(private val view: DshPage) : WebExtension.MessageDelegate, WebExtension.PortDelegate {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val scripts = mutableMapOf<Any, Pair<Set<String>, String>>()
    val listeners = mutableMapOf<String, Pair<Set<String>, Listener>>()
    var bridge: GeckoBridge? = null
    var ready = false
        private set
    var finished = false
    private var port: Port? = null
    private var token: String? = null
    private var sequence = 0
    private val replies = mutableMapOf<String, PageReply>()
    private val waiting = mutableMapOf<Int, ValueCallback<String>>()

    private fun origin(url: String): String {
        val uri = Uri.parse(url)
        return "${uri.scheme}://${uri.encodedAuthority}"
    }

    fun requiresPort(url: String): Boolean {
        view.route?.let { if (!it.accepts(url)) return false }
        val site = origin(url)
        return bridge?.origin == site || listeners.values.any { site in it.first } ||
            scripts.values.any { site in it.first || "*" in it.first }
    }

    private fun trusted(candidate: Port, type: Int): Boolean {
        val sender = candidate.sender
        return sender.session === view.session && sender.isTopLevel && sender.environmentType == type &&
            sender.webExtension.isBuiltIn && sender.webExtension.id == "deck@dshdeck.local"
    }

    private fun current(candidate: Port): String? {
        val type = if (view.controller) MessageSender.ENV_TYPE_EXTENSION else MessageSender.ENV_TYPE_CONTENT_SCRIPT
        if (!trusted(candidate, type)) return null
        val source = view.logicalUrl(candidate.sender.url) ?: return null
        if (source.substringBefore('#') != view.url?.substringBefore('#')) return null
        return origin(source)
    }

    override fun onConnect(port: Port) {
        if (trusted(port, MessageSender.ENV_TYPE_EXTENSION) && view.prepare(port)) return
        val site = current(port)
        if (site == null || this.port != null || !requiresPort(view.url.orEmpty())) {
            port.disconnect()
            return
        }
        this.port = port
        port.setDelegate(this)
        if (view.route?.bootstrap == port.sender.url) {
            port.postMessage(JSONObject().put("op", "bootstrap"))
            return
        }
        val names = listeners.filterValues { site in it.first }.keys
        val start = scripts.values.filter { site in it.first || "*" in it.first }.map { it.second }
        val setup = JSONObject().put("op", "start").put("names", JSONArray(names)).put("scripts", JSONArray(start))
            .put("remote", view.route != null)
        bridge?.takeIf { view.local && it.origin == site }?.let { host ->
            val key = UUID.randomUUID().toString()
            token = key
            setup.put("bridge", host.describe(key))
        }
        names.forEach { name ->
            replies[name] = PageReply { value ->
                if (port === this.port && current(port) == site && name in listeners) {
                    port.postMessage(JSONObject().put("op", "reply").put("name", name).put("data", value))
                }
            }
        }
        port.postMessage(setup)
    }

    override fun onPortMessage(message: Any, port: Port) {
        if (this.port !== port || message !is JSONObject) return
        val site = current(port) ?: return
        val route = view.route
        if (route != null && port.sender.url == route.bootstrap) {
            if (message.optString("op") == "handoff") {
                val value = route.handoff(view.url, message.optString("marker")) ?: return
                port.postMessage(JSONObject().put("op", "grant").put("value", value))
            }
            return
        }
        when (message.optString("op")) {
            "ready" -> {
                if (ready) return
                val status = message.optInt("status")
                if (route != null && status in 400..599) {
                    view.webViewClient.onReceivedHttpError(view, DshPage.Request(port.sender.url),
                        WebResourceResponse("text/plain", "UTF-8", status, "Error", emptyMap(), null))
                }
                ready = true
                if (finished) {
                    view.commit()
                    view.url?.let { view.webViewClient.onPageFinished(view, it) }
                }
            }
            "message" -> {
                val name = message.opt("name") as? String ?: return
                val data = message.opt("data") as? String ?: return
                if (data.length > 5 * 1024 * 1024) return
                val (origins, listener) = listeners[name] ?: return
                val reply = replies[name] ?: return
                if (site in origins) listener(view, WebMessageCompat(data), Uri.parse(site), true, reply)
            }
            "result" -> {
                val callback = waiting.remove(message.optInt("id")) ?: return
                callback.onReceiveValue(message.optString("data", "null"))
            }
            "error" -> {
                val kind = message.optString("kind").takeIf {
                    it in listOf("SyntaxError", "ReferenceError", "TypeError", "RangeError", "Error")
                } ?: return
                view.webChromeClient?.onConsoleMessage(ConsoleMessage(kind, view.url.orEmpty(),
                    message.optInt("line"), ConsoleMessage.MessageLevel.ERROR))
            }
        }
    }

    fun authenticated(key: String): GeckoBridge? {
        if (key != token) return null
        val site = current(port ?: return null) ?: return null
        return bridge?.takeIf { it.origin == site }
    }

    fun evaluate(script: String, callback: ValueCallback<String>?) {
        val target = port
        if (view.controller || target == null || current(target) == null) {
            callback?.onReceiveValue("null")
            return
        }
        val id = ++sequence
        if (callback != null) {
            waiting[id] = callback
            scope.launch {
                delay(10_000)
                waiting.remove(id)?.onReceiveValue("null")
            }
        }
        target.postMessage(JSONObject().put("op", "evaluate").put("script", script).put("id", if (callback != null) id else 0))
    }

    fun action(data: JSONObject) {
        val target = port ?: return
        if (view.controller && current(target) != null) target.postMessage(JSONObject().put("op", "action").put("data", data))
    }

    fun signedIn() {
        val target = port ?: return
        if (view.route != null && current(target) != null) target.postMessage(JSONObject().put("op", "signedIn"))
    }

    override fun onDisconnect(port: Port) {
        if (this.port === port) revoke()
    }

    fun revoke() {
        val old = port
        port = null
        ready = false
        finished = false
        token = null
        replies.clear()
        old?.disconnect()
        val callbacks = waiting.values.toList()
        waiting.clear()
        callbacks.forEach { it.onReceiveValue("null") }
    }

    fun close() {
        revoke()
        scope.cancel()
        bridge = null
        scripts.clear()
        listeners.clear()
    }
}
