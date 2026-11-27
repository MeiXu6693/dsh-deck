package com.wangzan101.mika.core.harness

import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*

/** ACP v1 uses one JSON-RPC message per line. The reader remains active during a permission prompt. */
class AcpClient(
    private val scope: CoroutineScope,
    input: InputStream,
    output: OutputStream,
    private val update: (JsonObject) -> Unit,
    private val permission: suspend (JsonObject) -> JsonObject,
) : AutoCloseable {
    private val reader = input.bufferedReader()
    private val writer = output.bufferedWriter()
    private val ids = AtomicLong()
    private val replies = ConcurrentHashMap<JsonElement, CompletableDeferred<JsonObject>>()
    private val state = Any()
    private var closed = false

    init {
        thread(name = "mika-acp-reader", isDaemon = true) {
            try {
                while (true) {
                    val text = readMessage() ?: break
                    val message = Json.parseToJsonElement(text) as? JsonObject ?: error("Malformed ACP response")
                    dispatch(message)
                }
            } catch (_: Exception) {
                // All waiting requests are failed below, without recording protocol data.
            } finally {
                close()
            }
        }
    }

    private fun readMessage(): String? {
        val line = StringBuilder()
        while (line.length < MAX_MESSAGE) {
            when (val ch = reader.read()) {
                -1 -> return null
                '\n'.code -> return line.toString()
                else -> line.append(ch.toChar())
            }
        }
        error("ACP message too large")
    }

    private fun dispatch(message: JsonObject) {
        val method = (message["method"] as? JsonPrimitive)?.contentOrNull
        val id = message["id"]
        val params = message["params"] as? JsonObject ?: empty
        when {
            method == null && id != null -> replies.remove(id)?.complete(message)
            method == "session/update" && id == null -> update(params)
            method == "session/request_permission" && id != null -> scope.launch {
                val result = permission(params)
                runCatching { send(buildJsonObject { put("id", id); put("result", result) }) }
            }
            method != null && id != null -> scope.launch {
                runCatching {
                    send(buildJsonObject {
                        put("id", id)
                        putJsonObject("error") { put("code", -32601); put("message", "Unsupported ACP request") }
                    })
                }
            }
        }
    }

    private fun send(fields: JsonObject) = synchronized(writer) {
        writer.write(JsonObject(fields + ("jsonrpc" to JsonPrimitive("2.0"))).toString())
        writer.newLine()
        writer.flush()
    }

    suspend fun request(method: String, params: JsonObject = empty, timeoutMs: Long = 30_000): JsonObject {
        val id = JsonPrimitive(ids.incrementAndGet())
        val wait = CompletableDeferred<JsonObject>()
        synchronized(state) {
            check(!closed) { "Harness ACP connection closed" }
            replies[id] = wait
        }
        try {
            send(buildJsonObject { put("id", id); put("method", method); put("params", params) })
            val response = withTimeout(timeoutMs) { wait.await() }
            return response["result"] as? JsonObject ?: error("Harness rejected ACP ${method.take(64)}")
        } finally {
            replies.remove(id)
        }
    }

    fun notify(method: String, params: JsonObject) =
        send(buildJsonObject { put("method", method); put("params", params) })

    override fun close() {
        synchronized(state) {
            if (closed) return
            closed = true
            replies.values.forEach { it.completeExceptionally(IllegalStateException("Harness ACP connection closed")) }
            replies.clear()
        }
    }

    companion object {
        private const val MAX_MESSAGE = 8 * 1024 * 1024
        private val empty = JsonObject(emptyMap())
    }
}
