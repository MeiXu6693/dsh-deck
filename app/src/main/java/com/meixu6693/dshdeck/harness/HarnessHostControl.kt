package com.meixu6693.dshdeck.harness

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** One command per connection to this DSH process. The startup channel supplies its credential. */
internal class HarnessHostControl(
    private val socketName: String,
    private val authorization: String,
) {
    suspend fun voice(action: String, token: String, index: Int? = null, chunk: String? = null): JsonObject =
        request("voice/$action") {
            put("id", token)
            index?.let { put("index", it) }
            chunk?.let { put("chunk", it) }
        }.jsonObject

    suspend fun schedules(): List<JsonObject> = request("schedule/catalog").jsonArray.map { it.jsonObject }

    suspend fun setScheduleActive(id: String, active: Boolean, expectedUpdatedAt: String?): JsonObject =
        request("schedule/set-active") {
            put("id", id)
            put("active", active)
            put("expectedUpdatedAt", expectedUpdatedAt?.let(::JsonPrimitive) ?: JsonNull)
        }.jsonObject

    suspend fun deleteSchedule(id: String, expectedUpdatedAt: String?): JsonObject =
        request("schedule/delete") {
            put("id", id)
            put("expectedUpdatedAt", expectedUpdatedAt?.let(::JsonPrimitive) ?: JsonNull)
        }.jsonObject

    suspend fun runSchedule(id: String): JsonObject =
        request("schedule/run") { put("id", id) }.jsonObject

    suspend fun scheduleOutcome(sessionId: String, messageId: String): JsonObject =
        request("schedule/outcome") {
            put("id", sessionId)
            put("messageId", messageId)
        }.jsonObject

    suspend fun ensureSession(id: String, cwd: String) {
        val session = request("session/ensure") {
            put("id", id)
            put("cwd", cwd)
        }.jsonObject
        check(session["id"] == JsonPrimitive(id) && session["cwd"] == JsonPrimitive(cwd))
    }

    suspend fun sessions(): List<JsonObject> = request("session/catalog").jsonArray.map { it.jsonObject }

    suspend fun sessionDirectory(id: String): String? = (request("session/directory") {
        put("id", id)
    } as? JsonPrimitive)?.takeUnless { it == JsonNull }?.content

    suspend fun cancelSession(id: String): Boolean =
        request("session/cancel") { put("id", id) }.jsonPrimitive == JsonPrimitive(true)

    // ------------------------------------------------------------------
    // Sandbox policy

    suspend fun defaultSandboxMode(): JsonObject = request("settings/default-sandbox-mode").jsonObject

    suspend fun setDefaultSandboxMode(mode: String): JsonObject =
        request("settings/default-sandbox-mode") { put("mode", mode) }.jsonObject

    // ------------------------------------------------------------------
    // DSH profile

    suspend fun modelSelection(starting: (() -> Boolean)? = null): SdkModelSelection =
        SdkModelSelection.parse(request("model/selection", starting).jsonObject)

    suspend fun hasConfiguredProvider(): Boolean = request("provider/configured") == JsonPrimitive(true)

    // The plugin may still be starting. Once connected, even a lost reply can mean
    // a schedule ran or a model was called. Never replay a request after writing.
    private suspend fun connect(starting: (() -> Boolean)?): LocalSocket {
        val address = LocalSocketAddress(socketName, LocalSocketAddress.Namespace.ABSTRACT)
        var failures = 0
        while (true) {
            val socket = LocalSocket()
            try {
                socket.connect(address)
                return socket
            } catch (error: IOException) {
                socket.close()
                failures++
                if (starting == null) {
                    if (failures == 5) throw error
                    delay(400L * failures)
                } else {
                    if (!starting()) throw error
                    delay(minOf(100L * failures, 1_000L))
                }
            }
        }
    }

    private suspend fun request(
        operation: String,
        starting: (() -> Boolean)? = null,
        fields: JsonObjectBuilder.() -> Unit = {},
    ): JsonElement = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("authorization", authorization)
            put("operation", operation)
            fields()
        }.toString().plus("\n").encodeToByteArray()
        require(body.size <= 64 * 1024) { "Harness control request exceeds limit" }
        connect(starting).use { socket ->
            ensureActive()
            check(socket.peerCredentials.uid == android.os.Process.myUid()) { "Unexpected control peer" }
            socket.soTimeout = 60_000
            socket.outputStream.write(body)
            val response = ByteArrayOutputStream()
            val input = socket.inputStream.buffered()
            while (true) {
                val byte = input.read()
                if (byte < 0) throw IOException("Harness host disconnected")
                if (byte == '\n'.code) break
                check(response.size() < 8 * 1024 * 1024) { "Harness host response exceeds limit" }
                response.write(byte)
            }
            val frame = Json.parseToJsonElement(response.toByteArray().decodeToString()).jsonObject
            frame["result"] ?: throw HarnessControlException.of(frame["error"])
        }
    }


}

/**
 * Runs [block] against the SDK host's control socket only while a host process is already
 * running, and returns null otherwise. Permission controls use this so drawing or opening
 * them never starts a host on their own.
 */
internal suspend fun <T> withRunningHarnessHost(
    context: Context,
    block: suspend (HarnessHostControl) -> T,
): T? {
    val host = HarnessSdkSessionHost.get(context)
    if (!host.isRunning()) return null
    val access = HarnessAccess.open(context)
    return host.withControl(access.sandbox, access.configuration, block)
}

/** A host-side refusal with a stable machine code, e.g. `package_manager_unavailable`. */
internal class HarnessControlException(
    val code: String,
    message: String,
    val hint: String? = null,
) : IllegalStateException(message) {
    companion object {
        fun of(element: JsonElement?): HarnessControlException {
            val objectValue = element as? JsonObject
            val code = (objectValue?.get("code") as? JsonPrimitive)?.contentOrNull ?: "harness_error"
            val message = (objectValue?.get("message") as? JsonPrimitive)?.contentOrNull ?: "Harness control request failed"
            val hint = (objectValue?.get("hint") as? JsonPrimitive)?.contentOrNull
            return HarnessControlException(code, message, hint)
        }
    }
}
