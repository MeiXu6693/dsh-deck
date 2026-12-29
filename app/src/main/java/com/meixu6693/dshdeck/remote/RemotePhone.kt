package com.meixu6693.dshdeck.remote

import com.meixu6693.dshdeck.cap.sandbox.WorkspaceKey
import com.meixu6693.dshdeck.core.harness.PhoneCapabilities
import com.meixu6693.dshdeck.core.harness.PhoneRequestSignature
import com.meixu6693.dshdeck.harness.PhoneControlSettings
import com.meixu6693.dshdeck.harness.WebPhoneBridge
import com.meixu6693.dshdeck.task.WebPhoneTurns
import java.net.Proxy
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/** One native lease per stream. Only the existing Android Use service can dispatch input. */
internal class RemotePhone(private val connection: RemoteConnection) {
    private class Lease(val handle: String, val session: String) {
        var bridge: WebPhoneBridge? = null
        var terminals: RemoteTerminals? = null
        var token: String? = null
        val apps = mutableSetOf<String>()
        val requests = mutableSetOf<String>()
        val cancelled = mutableSetOf<String>()
    }

    private val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
        .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false)
        .readTimeout(10, TimeUnit.MINUTES).callTimeout(10, TimeUnit.MINUTES).build()
    private var lease: Lease? = null

    fun superseded(handle: String) = lease?.let { it.handle != handle } == true
    fun owns(handle: String) = lease?.let { it.handle == handle && it.bridge != null } == true

    fun close(handle: String? = null) {
        val old = lease ?: return
        if (handle != null && handle != old.handle) return
        lease = null
        old.token = null
        http.dispatcher.cancelAll()
        old.terminals?.close()
        old.bridge?.close()
    }

    private fun canBind(session: String) = connection.phoneSession(session) &&
        (phoneServiceReady(connection) || PhoneControlSettings.get(connection).terminal.value in setOf("helper", "root"))

    suspend fun open(msg: JSONObject): Boolean {
        val session = msg.getString("session")
        require(session.matches(Regex("[a-zA-Z0-9_-]{1,128}")) && lease == null)
        if (!canBind(session)) return false
        val grant = Lease(msg.getString("handle"), session)
        lease = grant
        var accepted = false
        try {
            withContext(NonCancellable) {
                val endpoint = withContext(Dispatchers.IO) {
                    WebPhoneBridge.open(WorkspaceKey.Conversation("remote-" + UUID.randomUUID()), "/workspace",
                        WebPhoneTurns.producer(connection), PhoneControlSettings.get(connection))
                }
                if (lease !== grant || !canBind(session)) endpoint.close()
                else {
                    grant.bridge = endpoint
                    accepted = true
                }
            }
            return accepted
        } finally {
            if (!accepted) close(grant.handle)
        }
    }

    /** A remote DSH document can observe only the handoff of its still-bound phone request. */
    fun ownsHandoff(wire: String, callId: String): Boolean {
        val grant = lease ?: return false
        val bridge = grant.bridge ?: return false
        return connection.phoneSession(grant.session) && wire == "${bridge.hostId}.${grant.session}" &&
            callId in grant.requests && callId !in grant.cancelled
    }

    suspend fun handoff(msg: JSONObject): Boolean {
        val grant = requireNotNull(lease)
        val id = msg.getString("requestId")
        require(grant.handle == msg.getString("handle") && id in grant.requests && id !in grant.cancelled)
        if ("hand_to_user" !in PhoneControlSettings.get(connection).webTools() ||
            !connection.phoneSession(grant.session)) return false
        val wire = requireNotNull(grant.bridge).hostId + "." + grant.session
        val main = PhoneControlSettings.get(connection).operationScreen == "main"
        return WebPhoneTurns.openHandoff(connection.ui?.takeIf { connection.foreground } ?: return false, wire, id, main) == null
    }

    suspend fun cancel(msg: JSONObject) {
        val grant = lease ?: return
        val id = msg.getString("requestId")
        if (grant.handle != msg.getString("handle") || id !in grant.requests) return
        grant.cancelled.add(id)
        send(grant, null, "notifications/cancelled", JSONObject().put("requestId", id), "automatic")
    }

    suspend fun rpc(msg: JSONObject): JSONObject {
        val grant = requireNotNull(lease)
        require(grant.handle == msg.getString("handle") && grant.bridge != null)
        val frame = msg.getJSONObject("frame")
        val id = frame.getString("id")
        require(id.matches(Regex("[A-Za-z0-9_.:-]{1,256}")) && grant.requests.size < 8 && grant.requests.add(id))
        try {
            val method = frame.getString("method")
            val params = frame.getJSONObject("params")
            val scope = frame.getString("scope")
            require(scope == "automatic" || scope == "user")
            when (method) {
                "terminal/open", "terminal/read", "terminal/write", "terminal/close" -> {
                    require(scope == "automatic" && connection.phoneSession(grant.session) &&
                        params.getString("session") == grant.session && connection.controlling)
                    val terminals = grant.terminals ?: RemoteTerminals(connection.applicationContext).also { grant.terminals = it }
                    val result = terminals.handle(method, params)
                    require(lease === grant && connection.phoneSession(grant.session) && id !in grant.cancelled)
                    return result
                }
                "phone/capabilities", "tools/list" -> Unit
                "deck/claimTurn" -> require(params.getString("token").length in 1..64)
                "deck/releaseTurn" -> {
                    require(grant.token == params.getString("token"))
                    grant.token = null
                }
                "tools/call" -> {
                    val meta = params.getJSONObject("_meta")
                    val name = params.getString("name")
                    val token = meta.getString("turnToken")
                    require(grant.token == token && name in PhoneControlSettings.get(connection).webTools() &&
                        (name == "hand_to_user") == (scope == "user"))
                    if (name in PhoneCapabilities.appTools) {
                        // DSH handles app approval. Accept only identities listed on this stream.
                        require(meta.getString("cuaApplicationId") in grant.apps)
                    }
                }
                else -> error("Unsupported method")
            }
            require(grant === lease && id !in grant.cancelled)
            // Terminal recovery may bind the stream while the helper is down.
            // Only its read-only capability probe can run without a ready phone service.
            require(connection.phoneSession(grant.session))
            if (method == "deck/claimTurn" || method == "tools/call") require(phoneServiceReady(connection))
            val result = send(grant, id, method, params, scope)
            require(grant === lease && id !in grant.cancelled)
            if (!result.optBoolean("isError")) {
                if (method == "deck/claimTurn") grant.token = params.getString("token")
                if (method == "tools/call" && params.getString("name") == "phone_list_apps") {
                    // HarnessPhoneAccess independently verifies the package, user and signer.
                    val content = result.getJSONArray("content").getJSONObject(0).getString("text")
                    val apps = JSONObject(content).optJSONArray("apps") ?: return result
                    for (i in 0 until apps.length()) {
                        val app = apps.getJSONObject(i)
                        val key = app.optJSONObject("cuaIdentity")?.optString("id") ?: continue
                        if (key.isNotBlank()) grant.apps.add(key)
                    }
                }
            }
            return result
        } finally {
            grant.requests.remove(id)
            grant.cancelled.remove(id)
        }
    }

    private suspend fun send(grant: Lease, id: String?, method: String, params: JSONObject, scope: String): JSONObject {
        val endpoint = requireNotNull(grant.bridge)
        return withContext(Dispatchers.IO) {
            val bytes = JSONObject().put("jsonrpc", "2.0").put("method", method)
                .put("id", id).put("params", params).toString().toByteArray()
            val secret = endpoint.phoneAuthorization
            val request = Request.Builder().url(endpoint.phoneUrl)
                .header("Authorization", secret)
                .header(PhoneRequestSignature.HEADER, PhoneRequestSignature.sign(secret, bytes))
                .header("X-Deck-Session", endpoint.hostId + "." + grant.session)
                .header("X-Deck-Tool-Scope", scope)
                .post(bytes.toRequestBody("application/json".toMediaType())).build()
            http.newCall(request).execute().use { response ->
                require(response.isSuccessful)
                if (id == null) return@use JSONObject()
                val body = requireNotNull(response.body).source()
                require(!body.request(15L * 1024 * 1024 + 1))
                val reply = JSONObject(body.readUtf8())
                require(reply.getString("id") == id)
                reply.getJSONObject("result")
            }
        }
    }
}
