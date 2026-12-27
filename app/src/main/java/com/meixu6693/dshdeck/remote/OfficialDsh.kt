package com.meixu6693.dshdeck.remote

import android.webkit.WebView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * The site owns the browser session. The controller gets typed plugin results,
 * never cookies, arbitrary HTTP access or an endpoint chosen by the Web page.
 */
internal class OfficialDsh(
    val address: OfficialAddress, val binding: String, private val fresh: Boolean, private val dev: Boolean,
) {
    private val root = address.root
    private var document: JavaScriptReplyProxy? = null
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
        WebViewCompat.addWebMessageListener(view, "DeckSiteReply", setOf(address.origin)) { source, msg, origin, main, reply ->
            if (closed || !main || source !== view || origin.toString().trimEnd('/') != address.origin ||
                view.url?.substringBefore('#') != root.toString()) return@addWebMessageListener
            val raw = runCatching { msg.data }.getOrNull() ?: return@addWebMessageListener
            if (raw == "login" || raw == "page") {
                val ready = opening ?: return@addWebMessageListener
                if (!ready.isCompleted) {
                    document = reply
                    loginForm = raw == "login"
                    ready.complete(true)
                }
                return@addWebMessageListener
            }
            if (reply !== document || raw.length > MAX_REPLY) return@addWebMessageListener
            val result = runCatching { JSONObject(raw) }.getOrNull() ?: return@addWebMessageListener
            requests[result.optString("id")]?.complete(result)
        }
    }

    private suspend fun bind(view: WebView): Boolean {
        val ready = CompletableDeferred<Boolean>()
        opening = ready
        try {
            // This script runs at the clean mount only. No credentials are interpolated.
            view.evaluateJavascript("""
                (() => {
                  const base = ${JSONObject.quote(root.toString())};
                  if (window !== window.top || location.href.split('#')[0] !== base) return;
                  const port = window.DeckSiteReply;
                  const send = port.postMessage.bind(port);
                  const request = window.fetch.bind(window);
                  const lifetime = new AbortController();
                  window.addEventListener('pagehide', () => lifetime.abort(), { once: true });
                  port.onmessage = async event => {
                    if (location.href.split('#')[0] !== base || lifetime.signal.aborted) return;
                    const { id, path, body, timeout } = JSON.parse(event.data);
                    const abort = new AbortController();
                    const cancel = () => abort.abort();
                    const timer = setTimeout(cancel, timeout);
                    lifetime.signal.addEventListener('abort', cancel, { once: true });
                    try {
                      const token = path.startsWith('?token=');
                      const qr = path === '?login=qr';
                      const init = { method: token ? 'GET' : 'POST', mode: 'same-origin',
                        credentials: 'same-origin', cache: 'no-store', referrerPolicy: 'no-referrer',
                        redirect: token ? 'follow' : 'error', signal: abort.signal };
                      if (!token) {
                        init.headers = { 'Content-Type': qr ? 'text/plain' : 'application/json' };
                        init.body = qr ? body : JSON.stringify(body);
                      }
                      const response = await request(base + path, init);
                      const result = { id, status: response.status };
                      if (!token && !qr && response.status === 200 &&
                          response.headers.get('content-type')?.split(';')[0].trim() === 'application/json') {
                        const text = await response.text();
                        if (text.length > $MAX_REPLY) throw Error();
                        result.reply = JSON.parse(text);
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
                  send(document.querySelector('dsh-device-pairing, #token-form, #qr-notice') ? 'login' : 'page');
                })()
            """.trimIndent(), null)
            return withTimeoutOrNull(5000L) { ready.await() } == true
        } finally {
            if (opening === ready) opening = null
        }
    }

    private suspend fun request(path: String, body: Any?, timeout: Long): JSONObject {
        val port = document ?: throw IOException()
        val id = UUID.randomUUID().toString()
        val pending = CompletableDeferred<JSONObject>()
        val request = JSONObject().put("id", id).put("path", path).put("body", body).put("timeout", timeout * 1000)
        requests[id] = pending
        try {
            port.postMessage(request.toString())
            val result = withTimeoutOrNull(timeout * 1000 + 1000) { pending.await() } ?: throw IOException()
            if (result.optInt("status") == 0 || port !== document) throw IOException()
            return result
        } finally {
            requests.remove(id)
        }
    }

    // Always navigate to the clean mount first. A forward-auth provider
    // receives that URL, never a login code in the return address. Only
    // redeem a code once the mount has served DSH's sign-in page.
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
            val response = if (qr) request("?login=qr", ticket, 20)
                else request("?token=$token", null, 20)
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

    fun navigating() {
        authenticated = false
        document = null
        loginForm = false
        opening?.complete(false)
        requests.values.toList().forEach { it.complete(JSONObject()) }
    }

    fun needsLogin() { waiting = true }

    suspend fun verify(view: WebView, unauthorized: Boolean): String? {
        val response = try {
            if (!bind(view)) return "network"
            if (loginForm || unauthorized) return "login"
            rpc("remoteConnection/status", JSONObject().put("id", JSONObject.NULL))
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
        WebViewCompat.getProfile(view).cookieManager.flush()
    }

    fun destroy() {
        closed = true
        pending = null
        navigating()
        if (!saved) runCatching { clearProfile(address.id) }
    }

    private suspend fun rpc(method: String, args: JSONObject, timeout: Long = 16): JSONObject {
        val id = UUID.randomUUID().toString()
        val message = JSONObject().put("type", "client-request").put("rpcId", id)
            .put("method", method).put("payload", JSONObject().put("args", args))
        val response = request("api/$method", message, timeout)
        val reply = response.remove("reply") as? JSONObject ?: return response
        require(reply.getString("type") == "server-response" && reply.getString("rpcId") == id)
        return response.put("value", reply.getJSONObject("result"))
    }

    suspend fun dispatch(msg: JSONObject): JSONObject {
        require(authenticated && binding == msg.getString("binding"))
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
            val result = request("api/$BUNDLE/phone", frame, if (op == "read") 30 else 16)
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
