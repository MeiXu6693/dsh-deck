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
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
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
    internal data class PluginUpdateStatus(
        val installed: String,
        val target: String,
        val available: Boolean,
    )

    internal data class PluginUpdateResult(
        val version: String,
        val application: String,
        val changed: Boolean,
    )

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

    suspend fun draftSkill(trace: String, provider: String, model: String, input: String): String =
        request("skill/draft") {
            put("id", trace)
            put("provider", provider)
            put("model", model)
            put("input", input)
        }.jsonPrimitive.content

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

    /**
     * 归档 / 置顶 DSH 会话:改的是 DSH workspace 注册表里的归档集合和置顶集合。
     * [archived] / [pinned] 为 null 表示这次不改那一项。
     */
    suspend fun setSessionState(id: String, archived: Boolean? = null, pinned: Boolean? = null): SessionState {
        val result = request("session/state") {
            put("id", id)
            if (archived != null) put("archived", archived)
            if (pinned != null) put("pinned", pinned)
        }.jsonObject
        return if (result["unknown"]?.jsonPrimitive?.boolean == true) SessionState.Unknown else SessionState.Applied
    }

    /** 同步结果:写进去了,或者 DSH 里根本没有这个会话(不必再补)。 */
    internal enum class SessionState { Applied, Unknown }

    /**
     * 改名:DSH 的标题只能写进 live 会话(`session/title` 事件),所以传 false 时
     * 表示这个会话还没 resume 起来,调用方留着下次再补。
     */
    suspend fun setSessionTitle(id: String, title: String): Boolean =
        request("session/title") {
            put("id", id)
            put("title", title)
        }.jsonObject["live"]?.jsonPrimitive?.boolean == true

    // ------------------------------------------------------------------
    // Settings forms

    /** Current Timeline projection view for a live session: task trees, annotations, reports, fold error. */
    suspend fun timelineView(sessionId: String): JsonObject =
        request("timeline/view") { put("sessionId", sessionId) }.jsonObject

    suspend fun readSetting(namespace: String, field: String): JsonObject = request("settings/read") {
        put("namespace", namespace)
        put("field", field)
    }.jsonObject

    suspend fun writeSetting(namespace: String, field: String, value: JsonPrimitive, revision: Int): Boolean =
        request("settings/write") {
            put("namespace", namespace)
            put("field", field)
            put("value", value)
            put("revision", revision)
        }.jsonPrimitive.boolean

    /** Write one nested settings field with the revision the catalog reported. */
    suspend fun writeSettingPath(
        namespace: String,
        path: List<String>,
        value: JsonElement,
        revision: Int?,
    ): JsonObject = request("settings/write-path") {
        put("namespace", namespace)
        put("path", buildJsonArray { path.forEach { add(JsonPrimitive(it)) } })
        put("value", value)
        if (revision != null) put("revision", revision)
    }.jsonObject

    // ------------------------------------------------------------------
    // Sandbox policy

    suspend fun defaultSandboxMode(): JsonObject = request("settings/default-sandbox-mode").jsonObject

    suspend fun setDefaultSandboxMode(mode: String): JsonObject =
        request("settings/default-sandbox-mode") { put("mode", mode) }.jsonObject

    suspend fun sessionSandboxMode(sessionId: String): JsonObject =
        request("session/sandbox-mode") { put("id", sessionId) }.jsonObject

    suspend fun setSessionSandboxMode(sessionId: String, mode: String): JsonObject =
        request("session/sandbox-mode") {
            put("id", sessionId)
            put("mode", mode)
        }.jsonObject

    /** Effective bash timeout/output limits reported by the host plugin; null when unavailable. */
    suspend fun bashLimits(): JsonObject? = request("bash/limits") as? JsonObject

    // ------------------------------------------------------------------
    // Provider catalog

    suspend fun providerCatalog(): JsonObject = request("provider/catalog").jsonObject

    suspend fun pluginUpdateStatus(): PluginUpdateStatus {
        val result = request("plugin/status", PLUGIN_STATUS_TIMEOUT_MS).jsonObject
        return PluginUpdateStatus(
            installed = result["installed"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            target = result["target"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            available = result["available"]?.jsonPrimitive?.boolean == true,
        )
    }

    suspend fun updatePlugin(version: String): PluginUpdateResult {
        val result = request("plugin/update", PLUGIN_UPDATE_TIMEOUT_MS) {
            put("version", version)
        }.jsonObject
        return PluginUpdateResult(
            version = result["version"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            application = result["application"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            changed = result["changed"]?.jsonPrimitive?.boolean == true,
        )
    }

    // The plugin may still be starting. Once connected, even a lost reply can mean
    // a schedule ran or a model was called. Never replay a request after writing.
    private suspend fun connect(): LocalSocket {
        val address = LocalSocketAddress(socketName, LocalSocketAddress.Namespace.ABSTRACT)
        var failures = 0
        while (true) {
            val socket = LocalSocket()
            try {
                socket.connect(address)
                return socket
            } catch (error: IOException) {
                socket.close()
                if (++failures == 5) throw error
                delay(400L * failures)
            }
        }
    }

    private suspend fun request(
        operation: String,
        timeoutMs: Int = 60_000,
        fields: JsonObjectBuilder.() -> Unit = {},
    ): JsonElement = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("authorization", authorization)
            put("operation", operation)
            fields()
        }.toString().plus("\n").encodeToByteArray()
        require(body.size <= 64 * 1024) { "Harness control request exceeds limit" }
        connect().use { socket ->
            ensureActive()
            check(socket.peerCredentials.uid == android.os.Process.myUid()) { "Unexpected control peer" }
            socket.soTimeout = timeoutMs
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

    private companion object {
        const val PLUGIN_STATUS_TIMEOUT_MS = 180_000
        const val PLUGIN_UPDATE_TIMEOUT_MS = 900_000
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
    if (!host.liveStatus().running) return null
    val access = HarnessAccess.open(context)
    return host.withControl(access.sandbox, access.configuration, block)
}

/**
 * Like [withRunningHarnessHost] but boots the SDK host when it is idle, for settings
 * editors that must show live catalog data even outside a chat turn.
 */
internal suspend fun <T> withHarnessHost(
    context: Context,
    block: suspend (HarnessHostControl) -> T,
): T? = runCatching {
    val access = HarnessAccess.open(context)
    HarnessSdkSessionHost.get(context).withControl(access.sandbox, access.configuration, block)
}.getOrNull()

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
