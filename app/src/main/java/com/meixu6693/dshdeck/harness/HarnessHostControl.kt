package com.meixu6693.dshdeck.harness

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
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

/**
 * Android operations on the SDK host. The socket lives inside the app's private cache directory.
 *
 * Every call returns the DSH service's own state. Failures from the host arrive as
 * `{"error":{"code","message","hint"}}` and surface as [HarnessControlException], so the settings UI can
 * show a machine-readable reason instead of guessing.
 */
internal class HarnessHostControl(private val socketName: String) {
    constructor(path: File) : this(path.name)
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

    /**
     * Trusted persisted cwd for any session, including subagents. Bash uses
     * this; the phone tool binding keeps using [sessionDirectory], which
     * intentionally excludes subagents.
     */
    suspend fun sessionCwd(id: String): String? = (request("session/cwd") {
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

    /** The live DSH settings catalog: every configurable namespace, field, value, revision and secret state. */
    suspend fun settingsCatalog(): JsonObject = request("settings/catalog").jsonObject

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

    suspend fun testProvider(provider: String, model: String, sessionId: String? = null): JsonObject =
        request("provider/test") {
            put("provider", provider)
            put("model", model)
            if (sessionId != null) put("id", sessionId)
        }.jsonObject

    suspend fun setDefaultProvider(provider: String, model: String, reasoningEffort: String? = null): JsonObject =
        request("provider/set-default") {
            put("provider", provider)
            put("model", model)
            if (reasoningEffort != null) put("reasoningEffort", reasoningEffort)
        }.jsonObject

    suspend fun setProviderCredential(provider: String, apiKey: String, apiKeyEnv: String? = null): JsonObject =
        request("provider/set-credential") {
            put("provider", provider)
            put("apiKey", apiKey)
            if (apiKeyEnv != null) put("apiKeyEnv", apiKeyEnv)
        }.jsonObject

    suspend fun addProvider(
        provider: String,
        apiKey: String? = null,
        baseURL: String? = null,
        api: String? = null,
        model: String? = null,
        apiKeyEnv: String? = null,
        setDefault: Boolean = false,
        revision: Int? = null,
    ): JsonObject = request("provider/add") {
        put("provider", provider)
        if (apiKey != null) put("apiKey", apiKey)
        if (baseURL != null) put("baseURL", baseURL)
        if (api != null) put("api", api)
        if (model != null) put("model", model)
        if (apiKeyEnv != null) put("apiKeyEnv", apiKeyEnv)
        if (setDefault) put("setDefault", true)
        if (revision != null) put("revision", revision)
    }.jsonObject

    suspend fun removeProvider(provider: String, revision: Int? = null): JsonObject =
        request("provider/remove") {
            put("provider", provider)
            if (revision != null) put("revision", revision)
        }.jsonObject

    // ------------------------------------------------------------------
    // Credentials

    /**
     * Credential state for the refs this host knows about, plus any [refs] the caller owns.
     * Each row is only `ref`, `configured`, `source` and `writable`; values never cross the socket.
     */
    suspend fun credentialsList(refs: List<String> = emptyList()): JsonObject =
        request("credentials/list") {
            if (refs.isNotEmpty()) put("refs", buildJsonArray { refs.forEach { add(JsonPrimitive(it)) } })
        }.jsonObject

    /** Write one credential value. It leaves Android only for this request and is never echoed back. */
    suspend fun credentialsSet(ref: String, value: String): JsonObject =
        request("credentials/set") {
            put("ref", ref)
            put("value", value)
        }.jsonObject

    suspend fun credentialsDelete(ref: String): JsonObject =
        request("credentials/delete") { put("ref", ref) }.jsonObject

    // ------------------------------------------------------------------
    // Plugins

    suspend fun pluginCatalog(): JsonObject = request("plugin/list") {
        put("lang", java.util.Locale.getDefault().language)
    }.jsonObject

    suspend fun setPluginEnabled(entryId: String, enabled: Boolean): JsonObject =
        request("plugin/set-enabled") {
            put("entryId", entryId)
            put("enabled", enabled)
        }.jsonObject

    suspend fun setBundleEnabled(bundle: String, enabled: Boolean): JsonObject =
        request("plugin/set-enabled") {
            put("bundle", bundle)
            put("enabled", enabled)
        }.jsonObject

    suspend fun installPlugin(
        spec: String,
        enabled: Boolean? = null,
        requestId: String? = null,
        approvedBuilds: List<String>? = null,
    ): JsonObject = request("plugin/install", retry = false) {
        put("spec", spec)
        if (enabled != null) put("enabled", enabled)
        if (requestId != null) put("requestId", requestId)
        if (approvedBuilds != null) put("approvedBuilds", buildJsonArray { approvedBuilds.forEach { add(JsonPrimitive(it)) } })
    }.jsonObject

    suspend fun removePlugin(name: String): JsonObject =
        request("plugin/remove", retry = false) { put("name", name) }.jsonObject

    suspend fun updatePlugin(name: String, version: String): JsonObject =
        request("plugin/update", retry = false) {
            put("name", name)
            put("version", version)
        }.jsonObject

    suspend fun pluginVersions(name: String): JsonObject =
        request("plugin/versions") { put("name", name) }.jsonObject

    // ------------------------------------------------------------------
    // Plugin market indexes

    suspend fun marketIndexes(): JsonObject = request("index/list").jsonObject

    suspend fun setMarketIndexes(urls: List<String>): JsonObject =
        request("index/set") { put("urls", buildJsonArray { urls.forEach { add(JsonPrimitive(it)) } }) }.jsonObject

    suspend fun searchMarket(
        url: String,
        query: String,
        offset: Int = 0,
        limit: Int = 20,
        sort: String? = null,
        category: String? = null,
        labels: List<String>? = null,
    ): JsonObject = request("index/search") {
        put("url", url)
        put("query", query)
        put("offset", offset)
        put("limit", limit)
        if (sort != null) put("sort", sort)
        if (category != null) put("category", category)
        if (labels != null) put("labels", buildJsonArray { labels.forEach { add(JsonPrimitive(it)) } })
    }.jsonObject

    suspend fun marketEntry(url: String, name: String): JsonObject =
        request("index/entry") {
            put("url", url)
            put("name", name)
        }.jsonObject

    suspend fun installFromMarket(url: String, name: String, version: String? = null): JsonObject =
        request("index/install", retry = false) {
            put("url", url)
            put("name", name)
            if (version != null) put("version", version)
        }.jsonObject

    // ------------------------------------------------------------------
    // Diagnostics

    /** Mounted DSH services and loader phases. Never contains configuration values. */
    suspend fun diagnostics(): JsonObject = request("diagnostics/services").jsonObject

    suspend fun pluginStatus(): JsonObject? = request("settings/plugin-status") as? JsonObject

    suspend fun testModel(id: String, provider: String, model: String): Boolean = request("settings/test-model") {
        put("id", id)
        put("provider", provider)
        put("model", model)
    }.jsonPrimitive.boolean

    /** Same probe, keeping the host's structured error so the UI can say why it failed. */
    suspend fun testModelResult(id: String, provider: String, model: String): JsonObject =
        request("settings/test-model") {
            put("id", id)
            put("provider", provider)
            put("model", model)
        }.jsonObject

    /**
     * One request/response frame. A configuration write can restart the DSH
     * plugin that owns this socket, so an idempotent call is retried while the
     * new instance rebinds; non-idempotent package operations set [retry] to
     * false and surface the interruption instead.
     */
    private suspend fun request(
        operation: String,
        retry: Boolean = true,
        fields: JsonObjectBuilder.() -> Unit = {},
    ): JsonElement = withContext(Dispatchers.IO) {
        var attempt = 0
        var failure: IOException? = null
        while (attempt < 5) {
            try {
                return@withContext exchange(operation, fields)
            } catch (error: IOException) {
                failure = error
                attempt++
                if (!retry || attempt >= 5) break
                delay(400L * attempt)
            }
        }
        throw failure ?: IOException("Harness host disconnected")
    }

    private fun exchange(operation: String, fields: JsonObjectBuilder.() -> Unit): JsonElement {
        val body = buildJsonObject {
            put("operation", operation)
            fields()
        }.toString()
        return LocalSocket().use { socket ->
            socket.connect(LocalSocketAddress(socketName, LocalSocketAddress.Namespace.ABSTRACT))
            socket.soTimeout = 60_000
            socket.outputStream.write((body + "\n").encodeToByteArray())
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
