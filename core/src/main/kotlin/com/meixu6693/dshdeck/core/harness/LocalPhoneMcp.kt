package com.meixu6693.dshdeck.core.harness

import com.meixu6693.dshdeck.core.agent.ExternalTurn
import com.meixu6693.dshdeck.core.model.ToolSpec
import com.meixu6693.dshdeck.core.remote.HttpRequest
import com.meixu6693.dshdeck.core.remote.HttpResponse
import com.meixu6693.dshdeck.core.remote.MiniHttpServer
import com.meixu6693.dshdeck.core.safety.gate.ConfirmationRequest
import com.meixu6693.dshdeck.core.tool.ToolExecution
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*

/** One private endpoint, with the Android execution selected by the caller's SDK session. */
class LocalPhoneMcp(
    private val unboundTools: List<ToolSpec> = emptyList(),
    private val awaitBinding: suspend (String) -> Binding? = { null },
    private val serviceName: String = "deck_phone",
    /** 手机端点才挡人:设置端点不碰手机,不能被接管挂住。 */
    private val gateTakeover: Boolean = false,
    private val directCall: (suspend (String, JsonObject, suspend () -> ExternalTurn?) -> ToolExecution)? = null,
    private val resolve: (String?) -> Binding?,
) : AutoCloseable {
    data class Binding(val turn: ExternalTurn, val scope: CoroutineScope)

    constructor(turn: ExternalTurn, scope: CoroutineScope, gateTakeover: Boolean = false) :
        this(gateTakeover = gateTakeover, resolve = { Binding(turn, scope) })

    private val pending = ConcurrentHashMap<Pair<String, JsonElement>, Job>()
    // A cancel notification can arrive before the tools/call request it refers
    // to has registered its Job. Remember the bounded set of those early
    // cancels so the call fails closed instead of running to its timeout.
    private val earlyCancels = ConcurrentHashMap<Pair<String, JsonElement>, Long>()
    private val token = ByteArray(32).also(SecureRandom()::nextBytes).let {
        Base64.getUrlEncoder().withoutPadding().encodeToString(it)
    }
    val authorization = "Bearer $token"
    private val server = MiniHttpServer(InetSocketAddress("127.0.0.1", 0), ::handle, maxConnections = 4)
    val url: String get() = "http://127.0.0.1:${server.port}/mcp"

    init { server.start() }

    val descriptor: JsonObject get() = buildJsonObject {
        put("type", "http")
        put("name", serviceName)
        put("url", url)
        putJsonArray("headers") {
            add(buildJsonObject { put("name", "Authorization"); put("value", authorization) })
        }
    }

    private fun handle(req: HttpRequest): HttpResponse {
        if (!MessageDigest.isEqual(authorization.toByteArray(), req.header("authorization").orEmpty().toByteArray()))
            return HttpResponse.empty(401)
        if (req.path != "/mcp") return HttpResponse.empty(404)
        if (req.method != "POST") return HttpResponse.empty(405)
        val msg = runCatching { Json.parseToJsonElement(req.body.decodeToString()) as? JsonObject }.getOrNull()
            ?: return HttpResponse.empty(400)
        if (msg["jsonrpc"] != JsonPrimitive("2.0")) return HttpResponse.empty(400)
        val params = msg["params"] as? JsonObject ?: JsonObject(emptyMap())
        val method = (msg["method"] as? JsonPrimitive)?.contentOrNull
        val sessionId = req.header("x-deck-session")
        val id = msg["id"] ?: run {
            if (directCall != null && sessionId != null && method == "notifications/cancelled") {
                params["requestId"]?.let { cancelled ->
                    val key = sessionId to cancelled
                    if (pending[key]?.cancel() == null) {
                        if (earlyCancels.size >= 64) earlyCancels.clear()
                        earlyCancels[key] = System.currentTimeMillis()
                    }
                }
            }
            return HttpResponse.empty(202)
        }
        val binding = resolve(sessionId)
        val tools = if (directCall == null) binding?.turn?.tools ?: unboundTools.takeIf { sessionId != null }.orEmpty()
            else unboundTools.takeIf { sessionId != null }.orEmpty()
        val result = when (method) {
            "initialize" -> buildJsonObject {
                put("protocolVersion", "2025-06-18")
                putJsonObject("serverInfo") { put("name", serviceName); put("version", "1") }
                putJsonObject("capabilities") { putJsonObject("tools") { put("listChanged", false) } }
            }
            "ping" -> JsonObject(emptyMap())
            "tools/list" -> buildJsonObject {
                putJsonArray("tools") {
                    for (tool in tools) add(buildJsonObject {
                        put("name", tool.name)
                        put("description", tool.description)
                        put("inputSchema", Json.parseToJsonElement(tool.parametersJsonSchema))
                    })
                }
            }
            "tools/call" -> {
                val name = (params["name"] as? JsonPrimitive)?.contentOrNull
                val args = params["arguments"] as? JsonObject ?: JsonObject(emptyMap())
                if (name == null || tools.none { it.name == name } ||
                    (params.containsKey("arguments") && params["arguments"] !is JsonObject))
                    return rpc(id, "error", buildJsonObject { put("code", -32602); put("message", "Invalid tool call") })
                suspend fun activeBinding(): Binding? = binding ?: sessionId?.let {
                    try {
                        awaitBinding(it)
                    } catch (failure: CancellationException) {
                        throw failure
                    } catch (_: Exception) {
                        null
                    }
                }
                if (sessionId != null && gateTakeover && runBlocking { UserTakeover.awaitRelease() }) {
                    return rpc(id, "result", buildJsonObject {
                        put("isError", true)
                        putJsonArray("content") {
                            add(buildJsonObject {
                                put("type", "text")
                                put("text", """{"ok":false,"error":"phone_in_use","message":"The phone is being used right now. Observe the screen again before requesting another action."}""")
                            })
                        }
                    })
                }
                val execution = if (directCall != null && sessionId != null) {
                    try {
                        runBlocking {
                            val callKey = sessionId to id
                            val lifetime = coroutineContext[Job]!!
                            check(pending.putIfAbsent(callKey, lifetime) == null)
                            if (earlyCancels.remove(callKey) != null) lifetime.cancel()
                            ensureActive()
                            try {
                                directCall.invoke(name, args) {
                                    activeBinding()?.let { active ->
                                        object : ExternalTurn by active.turn {
                                            override suspend fun approve(request: ConfirmationRequest): Boolean {
                                                val approval = active.scope.async { active.turn.approve(request) }
                                                return try { approval.await() } finally { approval.cancel() }
                                            }
                                        }
                                    }
                                }
                            } finally {
                                pending.remove(callKey, lifetime)
                            }
                        }
                    } catch (_: CancellationException) {
                        return rpc(id, "error", buildJsonObject {
                            put("code", -32800)
                            put("message", "Request cancelled")
                        })
                    }
                } else {
                    val active = runBlocking { activeBinding() }
                    if (active == null || active.turn.tools.none { it.name == name }) {
                        return rpc(id, "result", buildJsonObject {
                            put("isError", true)
                            putJsonArray("content") {
                                add(buildJsonObject {
                                    put("type", "text")
                                    put("text", """{"ok":false,"error":"phone_unavailable_for_session"}""")
                                })
                            }
                        })
                    }
                    val call = active.scope.async { active.turn.call(name, args) }
                    runBlocking { call.await() }
                }
                buildJsonObject {
                    put("isError", execution.content["ok"] == JsonPrimitive(false))
                    putJsonArray("content") {
                        add(buildJsonObject { put("type", "text"); put("text", execution.content.toString()) })
                        for (image in execution.images) add(buildJsonObject {
                            put("type", "image")
                            put("data", Base64.getEncoder().encodeToString(image))
                            put("mimeType", "image/png")
                        })
                    }
                }
            }
            else -> return rpc(id, "error", buildJsonObject { put("code", -32601); put("message", "Unknown method") })
        }
        return rpc(id, "result", result)
    }

    private fun rpc(id: JsonElement, key: String, value: JsonObject) = HttpResponse.json(200, buildJsonObject {
        put("jsonrpc", "2.0"); put("id", id); put(key, value)
    }.toString())

    override fun close() {
        pending.values.forEach { it.cancel() }
        server.stop()
    }
}
