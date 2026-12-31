package com.meixu6693.dshdeck.remote

import android.os.Handler
import android.os.Looper
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.BufferedSink
import okio.ByteString
import org.json.JSONObject

/** Android networking for the bundled upstream client. No cookie jar or redirects. */
internal class RemoteNetwork(
    builder: OkHttpClient.Builder = OkHttpClient.Builder(),
    private val revoke: (lastSocketLost: Boolean) -> Unit,
) {
    private val client = builder.followRedirects(false).followSslRedirects(false)
        .pingInterval(20, TimeUnit.SECONDS).retryOnConnectionFailure(false).callTimeout(20, TimeUnit.SECONDS).build()
    // Only discovery reads and the HTTP upgrade can try another address or
    // replace a stale pooled connection. Never replay an established socket.
    private val discovery = client.newBuilder().retryOnConnectionFailure(true).build()
    private val sockets = mutableMapOf<Long, WebSocket>()
    private val main = Handler(Looper.getMainLooper())
    private var gateway: String? = null
    private val relays = mutableSetOf<String>()
    val connected get() = sockets.isNotEmpty() && gateway != null

    suspend fun api(msg: JSONObject) = withContext(Dispatchers.IO) {
        val url = msg.getString("url").toHttpUrl()
        require(url.isHttps && url.host == HOST && url.port == 443 && url.username.isEmpty() &&
            url.password.isEmpty() && url.fragment == null && url.encodedPath.startsWith("/api/v1/"))
        val path = url.encodedPath.removePrefix("/api/v1/")
        val request = Request.Builder().url(url)
        val pairing = path == "device-pairing/resolve" || pairingAction.matches(path)
        if (pairing) {
            require(msg.getString("method") == "POST" && !msg.has("authorization") && url.query == null)
            require(msg.getString("body").toByteArray().size <= 8192)
            if (path != "device-pairing/resolve") {
                val proof = msg.getString("proof")
                require(proof.matches(Regex("[A-Za-z0-9_-]{43}")))
                request.header("X-DSH-Pairing-Proof", proof)
            }
        }
        val method = msg.getString("method")
        val lookup = path == "device-directory" || path == "devices" ||
            path.startsWith("devices/") || path.startsWith("routing/hosts/")
        when (method) {
            "GET" -> require(lookup || path == "auth/me" || path == "auth/oauth/providers" ||
                path.startsWith("auth/oauth/"))
            "PATCH" -> {
                require(path.matches(Regex("account/devices/[A-Za-z0-9_-]{1,128}")) &&
                    url.query == null && msg.getString("authorization").startsWith("Bearer "))
                val body = JSONObject(msg.getString("body"))
                val name = body.get("name") as String
                require(body.length() == 1 && name.length in 1..128 && name.isNotBlank() &&
                    name == name.trim() && !Regex("[\\p{Cc}\\p{Cf}]").containsMatchIn(name))
                request.patch(jsonBody(body.toString()))
            }
            "POST" -> {
                require(pairing || path in setOf("auth/login", "auth/2fa/verify", "auth/refresh", "devices/register") ||
                    path.startsWith("auth/oauth/"))
                request.post(jsonBody(msg.getString("body")))
            }
            else -> error("Invalid request")
        }
        if (msg.has("authorization")) request.header("Authorization", msg.getString("authorization"))
        val http = if (method == "GET" && lookup) discovery else client
        http.newCall(request.header("Accept", "application/json").build()).execute().use { response ->
            val source = requireNotNull(response.body).source()
            require(!source.request(4L * 1024 * 1024 + 1))
            JSONObject().put("text", source.readUtf8()).put("status", response.code)
        }
    }

    // Also prevent HTTP follow-ups (e.g. 503 with Retry-After: 0) from
    // reusing a login, pairing proof, refresh token or rename request.
    private fun jsonBody(value: String) = object : RequestBody() {
        private val bytes = value.toByteArray()
        override fun isOneShot() = true
        override fun contentLength() = bytes.size.toLong()
        override fun contentType() = "application/json".toMediaType()
        override fun writeTo(sink: BufferedSink) { sink.write(bytes) }
    }

    fun authorize(origin: String) {
        val url = origin.toHttpUrl()
        require(url.isHttps && url.username.isEmpty() && url.password.isEmpty() && url.toString() == origin + "/")
        disconnect()
        gateway = "wss://" + origin.removePrefix("https://") + "/ws/v1/connect"
    }

    fun socket(msg: JSONObject, emit: (JSONObject) -> Unit) {
        val id = msg.getLong("id")
        fun event(type: String) = JSONObject().put("id", id).put("event", type)
        fun ended(error: Boolean, code: Int = 1006, reason: String = "") {
            sockets.remove(id)?.let { socket ->
                closeAsync(listOf(socket))
                if (sockets.isEmpty()) {
                    gateway = null
                    relays.clear()
                    revoke(true)
                }
            }
            // Carry the upstream close semantics without forwarding arbitrary server text.
            val safe = when (reason.trim()) {
                "server shutdown", "heartbeat timeout", "CONNECTION_FAILED",
                "AUTH_INVALID", "TOKEN_EXPIRED", "DEVICE_REVOKED", "rediscover gateway" -> reason.trim()
                "" -> ""
                else -> "other"
            }
            emit(event("close").put("error", error).put("code", code).put("reason", safe))
        }
        when (msg.getString("op")) {
            "socket.close" -> ended(false, 1000)
            "socket.send" -> {
                val text = msg.getString("data")
                val socket = sockets[id] ?: return
                if (!socket.send(text)) ended(true)
                else emit(event("sent").put("size", text.length))
            }
            "socket.open" -> {
                if (id in sockets) return
                val endpoint = msg.getString("url")
                val control = endpoint == gateway
                if (!endpoint.startsWith("wss://") || gateway == null || (!control && endpoint !in relays) ||
                    sockets.size >= 4) return ended(true)
                val request = Request.Builder().url(endpoint).build()
                require(request.url.username.isEmpty() && request.url.password.isEmpty() && request.url.fragment == null)
                sockets[id] = discovery.newWebSocket(request, object : WebSocketListener() {
                    private fun deliver(socket: WebSocket, block: () -> Unit) {
                        main.post { if (sockets[id] === socket) block() }
                    }
                    override fun onOpen(webSocket: WebSocket, response: Response) =
                        deliver(webSocket) { emit(event("open")) }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        if (text.length > 4 * 1024 * 1024) return deliver(webSocket) { ended(true) }
                        val relay = if (control && text.length < 128 * 1024 && "relayEndpoint" in text) {
                            runCatching {
                                val frame = JSONObject(text)
                                if (frame.getString("type") == "connect.accepted")
                                    frame.getJSONObject("payload").getString("relayEndpoint") else null
                            }.getOrNull()
                        } else null
                        deliver(webSocket) {
                            if (relay != null && relays.size < 8) relays.add(relay)
                            emit(event("message").put("data", text))
                        }
                    }

                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) =
                        onMessage(webSocket, bytes.utf8())
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) =
                        deliver(webSocket) { ended(false, code, reason) }
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
                        deliver(webSocket) { ended(true) }
                })
            }
        }
    }

    fun disconnect() {
        gateway = null
        relays.clear()
        val active = sockets.values.toList()
        sockets.clear()
        revoke(false)
        closeAsync(active)
    }

    fun destroy() {
        disconnect()
        client.dispatcher.executorService.execute {
            client.dispatcher.cancelAll()
            client.connectionPool.evictAll()
        }
    }

    // Detach sockets and revoke phone access synchronously. Conscrypt may write a
    // TLS close alert even during cancellation, so actual I/O belongs off-main.
    private fun closeAsync(active: List<WebSocket>) {
        if (active.isEmpty()) return
        client.dispatcher.executorService.execute { active.forEach { it.cancel() } }
    }

    companion object {
        const val HOST = "dsh.r2049.cn"
        private val pairingAction = Regex(
            "device-pairing/sessions/[a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}/(?:claim|mobile/(?:status|cancel))",
        )
    }
}
