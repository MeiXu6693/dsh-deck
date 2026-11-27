package com.wangzan101.mika.harness

import android.content.Context
import com.wangzan101.mika.cap.sandbox.AndroidSandbox
import com.wangzan101.mika.cap.sandbox.RuntimePreparer
import com.wangzan101.mika.cap.sandbox.SandboxState
import com.wangzan101.mika.core.agent.ExternalAgent
import com.wangzan101.mika.core.agent.ExternalTurn
import com.wangzan101.mika.core.agent.FailKind
import com.wangzan101.mika.core.agent.TaskState
import com.wangzan101.mika.core.cap.sandbox.SandboxStatus
import com.wangzan101.mika.core.harness.AcpClient
import com.wangzan101.mika.core.harness.LocalPhoneMcp
import com.wangzan101.mika.core.safety.gate.ConfirmationRequest
import com.wangzan101.mika.core.safety.gate.IrrevAction
import com.wangzan101.mika.settings.ProviderStore
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

internal class HarnessAgent(
    private val context: Context,
    private val conversation: String,
    private val runtime: java.io.File?,
    private val workspace: com.wangzan101.mika.cap.sandbox.WorkspaceKey.Project? = null,
) : ExternalAgent {
    private val settings = HarnessSettings(context)
    private val provider = settings.provider
    private val defaultFilePermission = settings.filePermission

    override suspend fun run(turn: ExternalTurn): TaskState = withContext(Dispatchers.IO) {
        if (runtime == null) return@withContext TaskState.Failed("Import a signed Harness runtime first.", FailKind.Environment)
        val providers = ProviderStore.get(context)
        val configured = provider.configured(providers)
        val credentials = configured?.credentials(providers) ?: return@withContext TaskState.Failed(
            "Configure the selected Harness provider in Mika settings.", FailKind.Environment,
        )
        RuntimePreparer.ensure(context, retryFailed = true)?.join()
        val state = SandboxState.get(context)
        val sandbox = AndroidSandbox(context, state)
        if ((sandbox.status() as? SandboxStatus.Ready)?.network != true)
            return@withContext TaskState.Failed("Harness requires the local ARM64 runtime with networking enabled.", FailKind.Environment)

        supervisorScope {
            val callbacks = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext[kotlinx.coroutines.Job]))
            val endpoint = LocalPhoneMcp(turn, callbacks)
            val workspaceId = workspace?.wire ?: "c:harness-$conversation"
            val cwd = if (workspace != null) "/workspace" else LEGACY_CWD
            val persisted = settings.session(conversation, workspaceId)
            val filePermission = persisted?.permission ?: defaultFilePermission
            var configDir: java.io.File? = null
            val process = try {
                val config = java.nio.file.Files.createTempDirectory(context.cacheDir.toPath(), "mika-acp-").toFile()
                configDir = config
                for (name in listOf("mika-acp.yml", "android-session-publish.cjs")) {
                    context.assets.open("harness/$name").use { input ->
                        java.io.File(config, name).outputStream().use { input.copyTo(it) }
                    }
                }
                sandbox.openProcess(workspaceId, listOf(
                    "/opt/mika-harness/bin/node", "--require", "/opt/mika-config/android-session-publish.cjs",
                    "/opt/mika-harness/node_modules/@deepseek-ai/dsh/lib/bin.js",
                    "--profile", "acp", "--patch", "/opt/mika-config/mika-acp.yml",
                ), cwd, credentials + mapOf(
                    "DSH_HOME" to "/workspace/.dsh",
                    "DSH_PERMISSION_MODE" to filePermission.mode,
                ), runtime, config)
            } catch (e: Throwable) {
                endpoint.close()
                callbacks.cancel()
                configDir?.deleteRecursively()
                throw e
            }
            val errors = thread(name = "mika-harness-stderr", isDaemon = true) {
                runCatching { process.stderr.use { input -> input.copyTo(java.io.OutputStream.nullOutputStream()) } }
            }
            val session = java.util.concurrent.atomic.AtomicReference<String?>()
            val calls = java.util.concurrent.ConcurrentHashMap<String, JsonObject>()
            val answer = StringBuilder()
            val acp = AcpClient(callbacks, process.stdout, process.stdin, update = { params ->
                if (params.string("sessionId") == session.get()) {
                    val update = params["update"] as? JsonObject
                    val toolId = update?.string("toolCallId")
                    when (update?.string("sessionUpdate")) {
                        "tool_call", "tool_call_update" -> if (toolId != null) {
                            if (update.string("status") in setOf("completed", "failed")) calls.remove(toolId)
                            else calls.merge(toolId, update) { a, b -> JsonObject(a + b) }
                        }
                    }
                    if (update?.string("sessionUpdate") == "agent_message_chunk") {
                        val text = (update["content"] as? JsonObject)?.string("text")
                        if (text != null) synchronized(answer) { turn.preview(answer.append(text).toString()) }
                    }
                }
            }, permission = { params -> permission(turn, session.get(), params, calls) })
            try {
                val hello = acp.request("initialize", buildJsonObject {
                    put("protocolVersion", 1)
                    putJsonObject("clientCapabilities") {}
                    putJsonObject("clientInfo") { put("name", "mika"); put("version", "1") }
                })
                require(hello["protocolVersion"] == JsonPrimitive(1)) { "Unsupported Harness ACP version" }
                val stored = persisted?.id
                val mount = buildJsonObject {
                    put("cwd", cwd)
                    putJsonArray("mcpServers") { add(endpoint.descriptor) }
                    stored?.let { put("sessionId", it) }
                }
                val config = if (stored == null) {
                    val created = acp.request("session/new", mount)
                    val id = requireNotNull(created.string("sessionId"))
                    settings.saveSession(conversation, workspaceId, id, filePermission)
                    session.set(id)
                    created
                } else {
                    val resumed = acp.request("session/resume", mount)
                    session.set(stored)
                    resumed
                }
                selectModel(acp, requireNotNull(session.get()), configured, config)
                val result = acp.request("session/prompt", buildJsonObject {
                    put("sessionId", session.get())
                    putJsonArray("prompt") {
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", "For Android tasks use the Mika phone tools individually. Observe the current screen before acting. The user must personally complete payment using hand_to_user.\n\n${turn.prompt}")
                        })
                    }
                }, timeoutMs = 55 * 60_000L)
                val text = synchronized(answer) { answer.toString() }
                when (result.string("stopReason")) {
                    "end_turn" -> if (text.isBlank()) TaskState.Failed("Harness returned no answer.", FailKind.Model)
                        else TaskState.Succeeded(text, verified = false, reviewed = false)
                    "cancelled" -> TaskState.Cancelled
                    else -> TaskState.Failed(text.ifBlank { "Harness stopped before completing the task." }, FailKind.Model)
                }
            } finally {
                endpoint.close()
                callbacks.cancel()
                val activeId = session.get()
                if (activeId != null) {
                    val params = buildJsonObject { put("sessionId", activeId) }
                    runCatching { acp.notify("session/cancel", params) }
                    withContext(NonCancellable) { runCatching { acp.request("session/close", params, timeoutMs = 1200) } }
                }
                acp.close()
                process.close()
                configDir?.deleteRecursively()
                errors.interrupt()
            }
        }
    }

    private suspend fun selectModel(acp: AcpClient, session: String, provider: HarnessProvider, config: JsonObject) {
        val options = (config["configOptions"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val model = options.firstOrNull { it.string("id") == "model" } ?: error("Harness model selector is unavailable")
        val groups = (model["options"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val group = groups.firstOrNull { it.string("group") == provider.route } ?: error("Selected Harness provider is unavailable")
        val choices = (group["options"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val value = choices.firstNotNullOfOrNull { choice ->
            choice.string("value")?.takeIf { id ->
                runCatching { Json.parseToJsonElement(id) == JsonArray(listOf(JsonPrimitive(provider.route), JsonPrimitive(provider.model))) }
                    .getOrDefault(false)
            }
        } ?: error("Selected Harness model is unavailable")
        if (value != model.string("currentValue")) acp.request("session/set_config_option", buildJsonObject {
            put("sessionId", session)
            put("configId", "model")
            put("value", value)
        })
    }

    private suspend fun permission(
        turn: ExternalTurn, session: String?, params: JsonObject, calls: Map<String, JsonObject>,
    ): JsonObject {
        val requested = params["toolCall"] as? JsonObject
        val tool = requested?.string("toolCallId")?.let { id -> calls[id]?.let { JsonObject(it + requested) } }
        val options = (params["options"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val allow = options.firstOrNull { it.string("kind") == "allow_once" }?.string("optionId")
        val deny = options.firstOrNull { it.string("kind") == "reject_once" }?.string("optionId")
        val title = tool?.string("title")
        val detail = tool?.get("rawInput")?.toString()
        val allowed = session != null && params.string("sessionId") == session && allow != null &&
            !title.isNullOrBlank() && !detail.isNullOrBlank() && detail.length <= 4000 &&
            turn.approve(ConfirmationRequest(IrrevAction.other, title, detail, null, "DeepSeek Harness"))
        currentCoroutineContext().ensureActive()
        val selected = if (allowed) allow else deny
        return buildJsonObject {
            putJsonObject("outcome") {
                put("outcome", if (selected == null) "cancelled" else "selected")
                selected?.let { put("optionId", it) }
            }
        }
    }

    private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull

    private companion object { const val LEGACY_CWD = "/workspace/project" }
}
