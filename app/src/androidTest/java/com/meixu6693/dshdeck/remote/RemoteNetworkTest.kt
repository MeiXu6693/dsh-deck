package com.meixu6693.dshdeck.remote

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.net.InetAddress
import java.net.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RemoteNetworkTest {
    private val server = MockWebServer()
    private lateinit var network: RemoteNetwork
    private var revocations = 0
    private val events = Channel<JSONObject>(Channel.UNLIMITED)

    @Before fun start() {
        val local = InetAddress.getByName("127.0.0.1")
        server.start(local, 0)
        // Use only loopback. The first address has no listener, as with
        // a cached route that stopped working during a network change.
        val builder = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).dns(object : Dns {
            override fun lookup(hostname: String) = listOf(InetAddress.getByName("127.0.0.2"), local)
        }).addInterceptor { chain ->
            val request = chain.request()
            val url = request.url.newBuilder().scheme("http").host("localhost").port(server.port).build()
            chain.proceed(request.newBuilder().url(url).build())
        }
        network = RemoteNetwork(builder) { revocations++ }
    }

    @After fun stop() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync { network.destroy() }
        server.shutdown()
    }

    private fun request(path: String, method: String = "GET") = JSONObject()
        .put("url", "https://${RemoteNetwork.HOST}/api/v1/$path").put("method", method)

    @Test fun discoveryTriesAnotherAddressWithoutFollowingRedirects() = runBlocking {
        server.enqueue(MockResponse().setBody("{}"))
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/unexpected"))
        assertEquals(200, network.api(request("device-directory")).getInt("status"))
        assertEquals(302, network.api(request("routing/hosts/fixture")).getInt("status"))
        assertEquals(2, server.requestCount)
    }

    @Test fun serverRetryHintNeverReplaysWrites() = runBlocking {
        // Prime the shared connection pool. The write must reach the server
        // once even though connecting to the first address would fail.
        server.enqueue(MockResponse().setBody("{}"))
        network.api(request("devices"))
        val writes = listOf(
            request("auth/login", "POST").put("body", "{}"),
            request("device-pairing/resolve", "POST").put("body", "{}"),
            request("account/devices/fixture", "PATCH")
                .put("authorization", "Bearer fixture").put("body", """{"name":"Test"}"""),
        )
        for ((index, msg) in writes.withIndex()) {
            server.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0"))
            assertEquals(503, network.api(msg).getInt("status"))
            assertEquals(index + 2, server.requestCount)
        }
    }

    private fun acceptSocket(): CompletableDeferred<WebSocket> {
        val peer = CompletableDeferred<WebSocket>()
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { peer.complete(webSocket) }
        }))
        return peer
    }

    private suspend fun socket(id: Long, url: String? = null) = withContext(Dispatchers.Main) {
        val message = JSONObject().put("id", id).put("op", if (url == null) "socket.close" else "socket.open")
        network.socket(message.put("url", url)) { events.trySend(it) }
    }

    private suspend fun expect(id: Long, event: String) {
        val next = withTimeout(8_000L) { events.receive() }
        assertEquals(id, next.getLong("id"))
        assertEquals(event, next.getString("event"))
    }

    @Test fun losingOnlyControlKeepsRelayAndLastSocketRevokesOnce() = runBlocking {
        val gateway = "wss://gateway.invalid/ws/v1/connect"
        val relay = "wss://relay.invalid/data"
        withContext(Dispatchers.Main) { network.authorize("https://gateway.invalid") }
        val initial = revocations
        val peer = acceptSocket()
        socket(1, gateway)
        expect(1, "open")
        val accepted = """{"type":"connect.accepted","payload":{"relayEndpoint":"$relay"}}"""
        assertTrue(peer.await().send(accepted))
        expect(1, "message")
        val data = acceptSocket()
        socket(2, relay)
        expect(2, "open")
        peer.await().close(1001, "")
        expect(1, "close")
        assertTrue(network.connected)
        assertEquals(initial, revocations)
        acceptSocket()
        socket(3, gateway)
        expect(3, "open")
        socket(3)
        expect(3, "close")
        assertTrue(data.await().close(1012, "server shutdown"))
        expect(2, "close")
        assertFalse(network.connected)
        assertEquals(initial + 1, revocations)
        socket(2)
        expect(2, "close")
        socket(4, relay)
        expect(4, "close")
        assertEquals(initial + 1, revocations)
        assertEquals(3, server.requestCount)
    }
}
