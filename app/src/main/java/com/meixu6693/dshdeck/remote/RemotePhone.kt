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
    private class Turn(val session: String, val token: String, val claimId: String) {
        val apps = mutableSetOf<String>()
    }

    private class Pending(val session: String, val localId: String, val handoff: Boolean) {
        var cancelled = false
    }

    private class Lease(val handle: String, val legacySession: String?) {
        var bridge: WebPhoneBridge? = null
        var terminals: RemoteTerminals? = null
        var turn: Turn? = null
        val requests = mutableMapOf<String, Pending>()
        val probe = UUID.randomUUID().toString()
    }

    private val sessionId = Regex("[a-zA-Z0-9_-]{1,128}")
    private val requestId = Regex("[A-Za-z0-9_.:-]{1,256}")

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
        old.turn = null
        http.dispatcher.cancelAll()
        old.terminals?.close()
        old.bridge?.close()
    }

    private fun canBind(session: String?) = connection.phoneBinding(session) &&
        (phoneServiceReady(connection) || PhoneControlSettings.get(connection).terminal.value in setOf("helper", "root"))

    suspend fun open(msg: JSONObject): Boolean {
        val session = if (msg.opt("session") === JSONObject.NULL) null else msg.get("session") as String
        require((session == null || session.matches(sessionId)) && lease == null)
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
        return connection.phoneBinding(grant.legacySession) &&
            "hand_to_user" in PhoneControlSettings.get(connection).webTools() &&
            grant.requests.values.any { it.handoff && !it.cancelled && it.localId == callId &&
                grant.turn?.session == it.session && wire == "${bridge.hostId}.${it.session}" }
    }

    suspend fun cancel(msg: JSONObject) {
        val grant = lease ?: return
        val id = msg.getString("requestId")
        if (grant.handle != msg.getString("handle")) return
        val session = msg.opt("session") as? String ?: return
        val call = grant.requests[id]
        if (call == null) {
            val turn = grant.turn?.takeIf { it.session == session && it.claimId == id } ?: return
            val released = send(grant, session, UUID.randomUUID().toString(), "deck/releaseTurn",
                JSONObject().put("token", turn.token), "automatic")
            if (!released.optBoolean("isError") && grant.turn === turn) grant.turn = null
            return
        }
        if (call.cancelled || call.session != session) return
        call.cancelled = true
        send(grant, call.session, null, "notifications/cancelled", JSONObject().put("requestId", call.localId), "automatic")
    }

    suspend fun rpc(msg: JSONObject): JSONObject {
        val grant = requireNotNull(lease)
        require(grant.handle == msg.getString("handle") && grant.bridge != null)
        val frame = msg.getJSONObject("frame")
        val id = frame.getString("id")
        val method = frame.getString("method")
        val params = frame.getJSONObject("params")
        val scope = frame.getString("scope")
        val handoff = method == "tools/call" && params.optString("name") == "hand_to_user"
        val session = grant.legacySession ?: when (val value = frame.get("session")) {
            JSONObject.NULL -> {
                // The v2 readiness probe cannot claim a turn or dispatch any tool.
                require(!connection.controlling && method == "phone/capabilities" && scope == "automatic")
                grant.probe
            }
            else -> (value as String).also { require(it.matches(sessionId) && connection.controlling) }
        }
        val localId = if (grant.legacySession == null && handoff) frame.getString("callId") else id
        require(id.matches(requestId) && localId.matches(requestId) && grant.requests.size < 8 &&
            id !in grant.requests && grant.requests.values.none { it.session == session && it.localId == localId })
        val call = Pending(session, localId, handoff)
        grant.requests[id] = call
        try {
            require(scope == "automatic" || scope == "user")
            require(connection.phoneBinding(grant.legacySession))
            val turn = grant.turn?.takeIf { it.session == session }
            when (method) {
                "terminal/open", "terminal/read", "terminal/write", "terminal/close" -> {
                    require(scope == "automatic" && params.getString("session") == session && connection.controlling)
                    val terminals = grant.terminals ?: RemoteTerminals(connection.applicationContext).also { grant.terminals = it }
                    val result = terminals.handle(method, params)
                    require(lease === grant && connection.phoneBinding(grant.legacySession) && !call.cancelled)
                    return result
                }
                "phone/capabilities", "tools/list" -> Unit
                "deck/claimTurn" -> require(params.getString("token").length in 1..64)
                "deck/releaseTurn" -> {
                    require(turn != null && turn.token == params.getString("token"))
                }
                "tools/call" -> {
                    val meta = params.getJSONObject("_meta")
                    val name = params.getString("name")
                    val token = meta.getString("turnToken")
                    require(turn != null && turn.token == token && name in PhoneControlSettings.get(connection).webTools() &&
                        (name == "hand_to_user") == (scope == "user"))
                    if (name in PhoneCapabilities.appTools) {
                        // Never reuse a different Session's enumeration or a previous turn's grant.
                        require(meta.getString("cuaApplicationId") in turn.apps)
                    }
                }
                else -> error("Unsupported method")
            }
            // Terminal recovery may bind the stream while the helper is down.
            // Only its read-only capability probe can run without a ready phone service.
            if (method == "deck/claimTurn" || method == "tools/call") require(phoneServiceReady(connection))
            val result = send(grant, session, localId, method, params, scope)
            require(grant === lease && connection.phoneBinding(grant.legacySession))
            if (!result.optBoolean("isError")) {
                if (method == "deck/claimTurn") {
                    if (call.cancelled) {
                        send(grant, session, UUID.randomUUID().toString(), "deck/releaseTurn", params, "automatic")
                        error("Claim cancelled")
                    }
                    grant.turn = Turn(session, params.getString("token"), id)
                }
                if (method == "deck/releaseTurn" && grant.turn === turn) grant.turn = null
                require(!call.cancelled)
                if (method == "tools/call" && params.getString("name") == "phone_list_apps") {
                    require(turn != null && grant.turn === turn)
                    // HarnessPhoneAccess independently verifies the package, user and signer.
                    val content = result.getJSONArray("content").getJSONObject(0).getString("text")
                    val apps = JSONObject(content).optJSONArray("apps") ?: return result
                    for (i in 0 until apps.length()) {
                        val app = apps.getJSONObject(i)
                        val key = app.optJSONObject("cuaIdentity")?.optString("id") ?: continue
                        if (key.isNotBlank()) turn.apps.add(key)
                    }
                }
            }
            return result
        } finally {
            grant.requests.remove(id)
        }
    }

    private suspend fun send(grant: Lease, session: String, id: String?, method: String, params: JSONObject, scope: String): JSONObject {
        val endpoint = requireNotNull(grant.bridge)
        return withContext(Dispatchers.IO) {
            val bytes = JSONObject().put("jsonrpc", "2.0").put("method", method)
                .put("id", id).put("params", params).toString().toByteArray()
            val secret = endpoint.phoneAuthorization
            val request = Request.Builder().url(endpoint.phoneUrl)
                .header("Authorization", secret)
                .header(PhoneRequestSignature.HEADER, PhoneRequestSignature.sign(secret, bytes))
                .header("X-Deck-Session", endpoint.hostId + "." + session)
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
