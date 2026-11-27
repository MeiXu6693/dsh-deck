package com.wangzan101.mika.core.harness

import com.wangzan101.mika.core.agent.ExternalTurn
import com.wangzan101.mika.core.remote.HttpRequest
import com.wangzan101.mika.core.remote.HttpResponse
import com.wangzan101.mika.core.remote.MiniHttpServer
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*

/** A capability scoped to one prompt. The token and listener disappear before the next prompt. */
class LocalPhoneMcp(
    private val turn: ExternalTurn,
    private val scope: CoroutineScope,
) : AutoCloseable {
    private val token = ByteArray(32).also(SecureRandom()::nextBytes).let {
        Base64.getUrlEncoder().withoutPadding().encodeToString(it)
    }
    private val authorization = "Bearer $token"
    private val server = MiniHttpServer(InetSocketAddress("127.0.0.1", 0), ::handle, maxConnections = 4)
    private val tools = turn.tools.associateBy { it.name }

    init { server.start() }

    val descriptor: JsonObject get() = buildJsonObject {
        put("type", "http")
        put("name", "mika_phone")
        put("url", "http://127.0.0.1:${server.port}/mcp")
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
        val id = msg["id"] ?: return HttpResponse.empty(202)
        val params = msg["params"] as? JsonObject ?: JsonObject(emptyMap())
        val result = when ((msg["method"] as? JsonPrimitive)?.contentOrNull) {
            "initialize" -> buildJsonObject {
                put("protocolVersion", "2025-06-18")
                putJsonObject("serverInfo") { put("name", "Mika phone"); put("version", "1") }
                putJsonObject("capabilities") { putJsonObject("tools") { put("listChanged", false) } }
            }
            "ping" -> JsonObject(emptyMap())
            "tools/list" -> buildJsonObject {
                putJsonArray("tools") {
                    for (tool in tools.values) add(buildJsonObject {
                        put("name", tool.name)
                        put("description", tool.description)
                        put("inputSchema", Json.parseToJsonElement(tool.parametersJsonSchema))
                    })
                }
            }
            "tools/call" -> {
                val name = (params["name"] as? JsonPrimitive)?.contentOrNull
                val args = params["arguments"] as? JsonObject ?: JsonObject(emptyMap())
                if (name !in tools || (params.containsKey("arguments") && params["arguments"] !is JsonObject))
                    return rpc(id, "error", buildJsonObject { put("code", -32602); put("message", "Invalid tool call") })
                val call = scope.async { turn.call(requireNotNull(name), args) }
                val execution = runBlocking { call.await() }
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

    override fun close() = server.stop()
}
