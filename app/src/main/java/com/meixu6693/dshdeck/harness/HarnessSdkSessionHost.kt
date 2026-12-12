package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.task.WebPhoneTurns

import android.content.Context
import android.util.Log
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.cap.sandbox.AndroidSandbox
import com.meixu6693.dshdeck.core.agent.ExternalTurn
import com.meixu6693.dshdeck.core.agent.AttachmentLines
import com.meixu6693.dshdeck.core.agent.FailKind
import com.meixu6693.dshdeck.core.agent.TaskState
import com.meixu6693.dshdeck.core.agent.harnessPhoneToolSpecs
import com.meixu6693.dshdeck.core.harness.AcpClient
import com.meixu6693.dshdeck.core.harness.LocalPhoneMcp
import com.meixu6693.dshdeck.core.safety.gate.ConfirmationRequest
import com.meixu6693.dshdeck.core.safety.gate.IrrevAction
import com.meixu6693.dshdeck.core.tool.ToolExecution
import com.meixu6693.dshdeck.task.TaskService
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*

/** Process-wide SDK connection shared by Harness conversations and projects. */
internal class HarnessSdkSessionHost private constructor(private val context: Context) {
    data class Configuration(
        val runtime: File,
        val provider: HarnessProvider,
        val credentials: Map<String, String>,
        val permissionMode: String?,
        val model: String? = null,
        val providerPreference: HarnessProvider = provider,
    )

    /** Live host/plugin state used by settings instead of “runtime is installed” guesses. */
    data class LiveStatus(
        val running: Boolean,
        val phoneReady: Boolean,
        val settingsReady: Boolean,
        val bash: HarnessBashSandbox.Status?,
        val bashLimits: BashLimits? = null,
    )

    /** Effective bash limits reported by the DSH host; null means the host did not expose them. */
    data class BashLimits(val timeoutMs: Long?, val maxOutputBytes: Long?) {
        companion object {
            fun parse(json: JsonObject): BashLimits = BashLimits(
                timeoutMs = (json["timeoutMs"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull(),
                maxOutputBytes = (json["maxOutputBytes"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull(),
            )
        }
    }

    private val lifecycle = Mutex()
    private val idleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var connection: Connection? = null
    private var idleStop: Job? = null
    private val providerInUse = kotlinx.coroutines.flow.MutableStateFlow<HarnessProvider?>(null)
    val activeProviderPreference: kotlinx.coroutines.flow.StateFlow<HarnessProvider?> = providerInUse

    /** Snapshot for settings/diagnostics; does not start a host as a side effect. */
    fun liveStatus(): LiveStatus {
        val current = connection ?: return LiveStatus(false, false, false, null)
        return LiveStatus(true, current.rpc.connected, current.settingsReady, current.bashStatus(), current.bashLimits)
    }

    fun settings(control: suspend () -> HarnessHostControl) = HarnessSettingsMcp(context, control,
        effectivePreference = { setting ->
            if (setting.id == "model.provider") providerInUse.value?.name?.let(::JsonPrimitive) else null
        },
        preferenceChanged = { setting ->
            if (setting.binding.effect == SettingEffect.AfterExecution) lifecycle.withLock {
                connection?.takeIf { it.users == 0 }?.let { host ->
                    idleStop?.cancel()
                    evictWhenIdle(host)
                }
            }
        })

    private fun finishUse(host: Connection) {
        host.users--
        if (host.users != 0) return
        if (!HarnessSettings(context).keepResident || host.configuration.providerPreference != HarnessSettings(context).provider) {
            evictWhenIdle(host)
        }
    }

    suspend fun run(
        sandbox: AndroidSandbox,
        configuration: Configuration,
        workspace: String,
        cwd: String,
        sessionId: String,
        turn: ExternalTurn,
    ): TaskState = withConnection(sandbox, configuration, workspace) { it.run(cwd, sessionId, turn) }

    suspend fun <T> withControl(
        sandbox: AndroidSandbox,
        configuration: Configuration,
        block: suspend (HarnessHostControl) -> T,
    ): T = withConnection(sandbox, configuration, "c:harness-host") { block(it.control) }

    suspend fun attachScheduled(attachment: HarnessScheduledAttachment, turn: ExternalTurn): TaskState {
        val host = lifecycle.withLock {
            connection?.takeIf { it.rpc.connected }?.also {
                idleStop?.cancel()
                idleStop = null
                it.users++
            }
        } ?: return TaskState.Failed(context.getString(R.string.harness_schedule_result_interrupted), FailKind.Environment)
        try {
            return host.attach(attachment, turn)
        } finally {
            withContext(NonCancellable) {
                lifecycle.withLock {
                    finishUse(host)
                }
            }
        }
    }

    private suspend fun <T> withConnection(
        sandbox: AndroidSandbox,
        configuration: Configuration,
        workspace: String,
        block: suspend (Connection) -> T,
    ): T {
        val host = lifecycle.withLock {
            idleStop?.cancel()
            idleStop = null
            val runtime = HarnessRuntime(context).active()
            val selectedConfiguration = if (runtime == null || runtime == configuration.runtime) configuration
                else configuration.copy(runtime = runtime)
            val current = connection
            if (current != null && (current.configuration != selectedConfiguration || !current.rpc.connected)) {
                check(current.users == 0) { "Harness is finishing another task or changing configuration." }
                connection = null
                current.stop()
                providerInUse.value = null
            }
            val selected = connection ?: launch(sandbox, selectedConfiguration, workspace).also {
                connection = it
                providerInUse.value = it.configuration.providerPreference
            }
            selected.users++
            selected
        }
        try {
            return block(host)
        } finally {
            withContext(NonCancellable) {
                lifecycle.withLock {
                    finishUse(host)
                }
            }
        }
    }

    private fun evictWhenIdle(host: Connection) {
        idleStop = idleScope.launch {
            do {
                delay(2_000)
                val waitForDueTask = lifecycle.withLock {
                    if (connection !== host || host.users != 0) return@launch
                    val requested = HarnessSettings(context)
                    if (requested.keepResident && requested.provider == host.configuration.providerPreference) return@launch
                    if (host.hasScheduledExecution() || HarnessAlarm.dueSoon(context, 2_000)) return@withLock true
                    connection = null
                    idleStop = null
                    providerInUse.value = null
                    try {
                        host.stop()
                        if (requested.keepResident) HarnessWakeService.start(context)
                    } catch (failure: CancellationException) {
                        throw failure
                    } catch (_: Exception) {
                        Log.w("HarnessHost", "Failed to stop the idle SDK")
                    }
                    false
                }
            } while (waitForDueTask)
        }
    }

    suspend fun stopIfIdle(): Boolean = lifecycle.withLock {
        val current = connection ?: return@withLock true
        if (current.users != 0) return@withLock false
        idleStop?.cancel()
        idleStop = null
        connection = null
        providerInUse.value = null
        current.stop()
        true
    }

    /** Keep the current runtime pinned until chat and DSH-owned scheduled work reach a safe point. */
    suspend fun <T : Any> changeRuntime(activate: suspend () -> T): T {
        while (true) {
            val result = lifecycle.withLock {
                val current = connection
                if (current != null && (current.users != 0 || current.hasScheduledExecution() ||
                        HarnessAlarm.dueSoon(context, 2_000))) return@withLock null
                withContext(NonCancellable) {
                    idleStop?.cancel()
                    idleStop = null
                    connection = null
                    providerInUse.value = null
                    current?.stop()
                    activate()
                }
            }
            if (result != null) return result
            delay(500)
        }
    }

    private suspend fun launch(sandbox: AndroidSandbox, configuration: Configuration, workspace: String): Connection {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val runs = ConcurrentHashMap<String, SessionRun>()
        WebPhoneTurns.watchSdkAlive { wire -> runs.containsKey(wire) }
        val published = CompletableDeferred<Connection>()
        val phoneSettings = PhoneControlSettings.get(context)
        val endpoint = LocalPhoneMcp(
            gateTakeover = true,
            claimPhone = { wire -> WebPhoneTurns.claimPhone(wire) },
            awaitPhone = { wire -> WebPhoneTurns.awaitPhone(wire) },
            leaseState = { WebPhoneTurns.leaseSnapshot() },
            preemptSession = { session -> WebPhoneTurns.preemptWaiting(session) },
            phoneGeneration = phoneSettings::generation,
            unboundTools = if (BuildConfig.HARNESS_PRODUCT) harnessPhoneToolSpecs() else emptyList(),
            awaitBinding = { sessionId ->
                withTimeoutOrNull(20_000) { published.await().awaitScheduledBinding(sessionId) }
            },
        ) { sessionId -> sessionId?.let(runs::get)?.binding }
        val settingsEndpoint = if (BuildConfig.HARNESS_PRODUCT) LocalPhoneMcp(
            unboundTools = HarnessSettingsMcp.tools,
            awaitBinding = { sessionId ->
                withTimeoutOrNull(20_000) { published.await().awaitScheduledBinding(sessionId) }
            },
            serviceName = "deck_settings",
            directCall = settings { published.await().control }::call,
            resolve = { sessionId -> sessionId?.let(runs::get)?.binding },
        ) else null
        val settingsEnvironment = settingsEndpoint?.let {
            mapOf("DECK_SETTINGS_MCP_URL" to it.url, "DECK_SETTINGS_MCP_AUTH" to it.authorization)
        }.orEmpty()
        val process = try {
            HarnessHost(context, sandbox, configuration.runtime).open(
                workspace, "/workspace", configuration.credentials + settingsEnvironment + buildMap {
                    configuration.permissionMode?.let { put("DSH_PERMISSION_MODE", it) }
                    put("DECK_PHONE_MCP_URL", endpoint.url)
                    put("DECK_PHONE_MCP_AUTH", endpoint.authorization)
                    put("DECK_SESSION_PHONE_MCP", "1")
                    put("DECK_ALARM_PROJECTION", "1")
                }, HarnessHost.Profile.Sdk, sharedWorkspaces = true,
            )
        } catch (failure: Throwable) {
            endpoint.close()
            settingsEndpoint?.close()
            scope.cancel()
            throw failure
        }
        teeHostStderr(process)
        val rpc = AcpClient(
            scope, process.stdout, process.stdin, update = {}, permission = { JsonObject(emptyMap()) },
            notification = { method, params ->
                val id = params.text("sessionId")
                val event = params["event"] as? JsonObject
                if (method == "session.event" && id != null && event != null) runs[id]?.events?.accept(event)
            },
            serverRequest = { method, params ->
                if (method != "approval/request") null
                else {
                    val run = params.text("sessionId")?.let(runs::get)
                    val allowed = run?.let {
                        runCatching { it.binding.scope.async { it.approve(params) }.await() }.getOrDefault(false)
                    } == true
                    buildJsonObject { put("outcome", if (allowed) "allowed-once" else "rejected") }
                }
            },
        )
        val host = Connection(context, configuration, scope, endpoint, settingsEndpoint, process, rpc, runs)
        published.complete(host)
        try {
            val info = rpc.request("initialize", buildJsonObject {
                put("cwd", if (com.meixu6693.dshdeck.cap.sandbox.DirectHost.enabled(context)) sandbox.harnessWorkRoot().canonicalPath else "/workspace")
                // Auto keeps the DSH profile's own provider/model; an explicit
                // preference sends its route and the app-selected model.
                if (configuration.providerPreference != HarnessProvider.Auto) {
                    put("provider", configuration.providerPreference.route)
                    configuration.model?.takeIf { it.isNotBlank() }?.let { put("model", it) }
                }
                put("approvalRequests", true)
            }, timeoutMs = 150_000)["serverInfo"] as? JsonObject
            check(info?.text("name") == "deepseek-harness-sdk-runtime")
            host.bashLimits = runCatching { host.control.bashLimits() }.getOrNull()?.let { BashLimits.parse(it) }
            return host
        } catch (failure: Throwable) {
            withContext(NonCancellable) { host.stop() }
            throw failure
        }
    }

    /**
     * Keep the SDK host's stderr readable after a failed turn.
     *
     * The host runs inside PRoot, so an uncaught plugin error, a crashing sandbox
     * seam or a refused bash call is only visible on this stream. Earlier builds
     * discarded it; keep one rotated tail in [STDERR_LOG] under the DSH home (the
     * directory the sandbox sees as /opt/deck-dsh-home) and mirror the lines that
     * name the Android bash seam to logcat, so `adb logcat` alone shows which step
     * failed as well.
     */
    private fun teeHostStderr(process: HarnessHost.Process) {
        val log = File(HarnessSkillLibrary.hostHome(context).apply { mkdirs() }, STDERR_LOG)
        runCatching {
            if (log.length() > STDERR_ROTATE_BYTES) {
                val previous = File(log.parentFile, STDERR_LOG_PREVIOUS)
                previous.delete()
                log.renameTo(previous)
            }
        }
        Log.i(TAG, "sdk stderr -> ${log.path}")
        thread(isDaemon = true, name = "deck-harness-sdk-stderr") {
            var written = 0L
            var mirrored = 0
            val line = java.io.ByteArrayOutputStream()
            fun mirror() {
                val text = line.toString("UTF-8")
                line.reset()
                if (mirrored >= STDERR_MIRROR_LIMIT || !STDERR_MIRROR.containsMatchIn(text)) return
                mirrored += 1
                Log.w(TAG, "sdk stderr: " + text.trim().take(STDERR_MIRROR_LENGTH))
            }
            runCatching {
                // Unbuffered on purpose: the app can be killed mid-turn, and a
                // buffered header would die with it. Every chunk is on disk at once.
                log.outputStream().use { output ->
                    output.write("=== ${java.util.Date()} sdk host start ===\n".toByteArray())
                    output.flush()
                    process.stderr.use { input ->
                        val buffer = ByteArray(8 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (written < STDERR_LOG_LIMIT) {
                                val kept = minOf(count.toLong(), STDERR_LOG_LIMIT - written).toInt()
                                output.write(buffer, 0, kept)
                                output.flush()
                                written += kept
                            }
                            for (index in 0 until count) {
                                val byte = buffer[index]
                                if (byte == '\n'.code.toByte() || line.size() >= STDERR_MIRROR_LENGTH) mirror()
                                else line.write(byte.toInt())
                            }
                        }
                        mirror()
                    }
                }
            }
            Log.i(TAG, "sdk stderr closed after $written bytes")
        }
    }

    private class Connection(
        private val context: Context,
        val configuration: Configuration,
        private val scope: CoroutineScope,
        private val endpoint: LocalPhoneMcp,
        private val settingsEndpoint: LocalPhoneMcp?,
        private val process: HarnessHost.Process,
        val rpc: AcpClient,
        private val runs: ConcurrentHashMap<String, SessionRun>,
    ) {
        var users = 0
        @Volatile var bashLimits: BashLimits? = null
        private val opened = ConcurrentHashMap.newKeySet<String>()
        private val phoneScreen = Mutex()
        val control = checkNotNull(process.control)
        val settingsReady: Boolean get() = settingsEndpoint != null && rpc.connected
        fun bashStatus(): HarnessBashSandbox.Status? = process.bashStatus()
        private val queuedReceipts = ConcurrentHashMap.newKeySet<String>()

        suspend fun awaitScheduledBinding(sessionId: String): LocalPhoneMcp.Binding? {
            if (!SESSION_IDENTIFIER.matches(sessionId)) return null
            var starting = false
            while (rpc.connected) {
                runs[sessionId]?.let { return it.binding }
                if (!starting) {
                    val task = loadSchedules(control).filter { it.receipt?.session == sessionId }
                        .sortedByDescending { it.receipt?.delivered }
                        .firstOrNull { candidate ->
                            val message = checkNotNull(candidate.receipt).message
                            control.scheduleOutcome(sessionId, message).text("status") == "delivered"
                        }
                    val receipt = task?.receipt
                    if (task != null && receipt != null) {
                        val conversation = resolveScheduledConversation(context, task, control) ?: return null
                        if (queuedReceipts.add(receipt.message)) {
                            try {
                                TaskService.attachHarnessSchedule(context, HarnessScheduledAttachment(
                                    conversation, sessionId, receipt.message, task.title, task.phonePermissionIdentity(),
                                ))
                            } catch (_: Exception) {
                                queuedReceipts.remove(receipt.message)
                                return null
                            }
                        }
                        starting = true
                    }
                }
                delay(if (starting) 100 else 250)
            }
            return null
        }

        suspend fun attach(attachment: HarnessScheduledAttachment, turn: ExternalTurn): TaskState {
            val sessionId = attachment.session
            val parent = currentCoroutineContext()
            val lifetime = SupervisorJob(parent[Job])
            val scheduled = ScheduledRun(attachment.message)
            val run = SessionRun(context, sessionId, turn, CoroutineScope(parent + lifetime), phoneScreen, scheduled)
            if (runs.putIfAbsent(sessionId, run) != null) {
                lifetime.cancel()
                return TaskState.Failed(context.getString(R.string.harness_schedule_result_interrupted), FailKind.Environment)
            }
            try {
                run.events.correlate(attachment.message)
                while (rpc.connected) {
                    val outcome = control.scheduleOutcome(sessionId, attachment.message)
                    when (outcome.text("status")) {
                        "delivered" -> delay(500)
                        "completed" -> return TaskState.Succeeded(outcome.text("answer").orEmpty())
                        else -> return TaskState.Failed(
                            outcome.text("answer")?.takeIf(String::isNotBlank)
                                ?: context.getString(R.string.harness_schedule_result_interrupted),
                            FailKind.Environment,
                        )
                    }
                }
                return TaskState.Failed(context.getString(R.string.harness_schedule_result_interrupted), FailKind.Environment)
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) {
                    runCatching { control.cancelSession(sessionId) }
                }
                throw cancelled
            } finally {
                withContext(NonCancellable) {
                    lifetime.cancelAndJoin()
                    run.releasePhone()
                    runs.remove(sessionId, run)
                    WebPhoneTurns.settle(sessionId)
                    queuedReceipts.remove(attachment.message)
                    scheduled.released.complete(Unit)
                }
            }
        }

        suspend fun run(cwd: String, sessionId: String, turn: ExternalTurn): TaskState {
            runs[sessionId]?.scheduled?.let { previous ->
                // Harness can expose a terminal receipt before Android releases the scheduled tool binding.
                withTimeoutOrNull(5_000) {
                    val status = control.scheduleOutcome(sessionId, previous.message).text("status")
                    if (status != null && status != "delivered") previous.released.await()
                }
            }
            val parent = currentCoroutineContext()
            val lifetime = SupervisorJob(parent[Job])
            val callbacks = CoroutineScope(parent + lifetime)
            val run = SessionRun(context, sessionId, turn, callbacks, phoneScreen)
            if (runs.putIfAbsent(sessionId, run) != null) {
                lifetime.cancel()
                return TaskState.Failed("This Harness session already has an Android task.", FailKind.Environment)
            }
            val session = buildJsonObject { put("sessionId", sessionId) }
            var submitted = false
            try {
                if (sessionId !in opened) {
                    control.ensureSession(sessionId, cwd)
                    rpc.request("session/resume", session, timeoutMs = 60_000)
                    opened += sessionId
                }
                // 会话这时候是 live 的：把 Deck 里改过、DSH 还没收到的标题补上。
                HarnessSessionSync.applyPendingTitle(context, control, sessionId)
                submitted = true
                val receipt = rpc.request("session/prompt", buildJsonObject {
                    put("sessionId", sessionId)
                    putJsonArray("contentBlocks") {
                        add(buildJsonObject {
                            put("type", "text")
                            val prompt = if (run.needsPhoneReadback) turn.prompt + "\n\n" +
                                context.getString(R.string.harness_phone_recovery_prompt) else turn.prompt
                            put("text", harnessAttachmentPaths(prompt, cwd))
                        })
                    }
                }, timeoutMs = 60_000)
                run.events.correlate(checkNotNull(receipt.text("messageId")))
                rpc.request("session/wait", session, timeoutMs = 55 * 60_000L)
                return run.events.result()
            } catch (failure: CancellationException) {
                if (submitted) withContext(NonCancellable) {
                    runCatching {
                        if (control.cancelSession(sessionId)) rpc.request("session/wait", session, timeoutMs = 8_000)
                    }
                }
                throw failure
            } finally {
                withContext(NonCancellable) {
                    lifetime.cancelAndJoin()
                    run.releasePhone()
                    runs.remove(sessionId, run)
                    WebPhoneTurns.settle(sessionId)
                }
            }
        }

        suspend fun hasScheduledExecution(): Boolean {
            if (!rpc.connected) return false
            return control.schedules().any { it["executionActive"] == JsonPrimitive(true) }
        }

        suspend fun stop() {
            try {
                if (rpc.connected) runCatching {
                    rpc.request("shutdown", timeoutMs = 5_000)
                    rpc.awaitDisconnect(8_000)
                }
            } finally {
                rpc.close()
                endpoint.close()
                settingsEndpoint?.close()
                scope.cancel()
                process.close()
            }
        }
    }

    private class ScheduledRun(val message: String) {
        val released = CompletableDeferred<Unit>()
    }

    private class SessionRun(
        context: Context,
        private val session: String,
        turn: ExternalTurn,
        callbacks: CoroutineScope,
        private val phoneScreen: Mutex,
        val scheduled: ScheduledRun? = null,
    ) {
        private val acquirePhone = Mutex()
        private var ownsPhone = false
        private val journal = context.getSharedPreferences(HarnessPhoneAccess.JOURNAL, Context.MODE_PRIVATE)
        val needsPhoneReadback: Boolean get() = journal.contains(session)

        val binding = LocalPhoneMcp.Binding(object : ExternalTurn by turn {
            override suspend fun call(name: String, arguments: JsonObject): ToolExecution = acquirePhone.withLock {
                if (!ownsPhone) {
                    phoneScreen.lock(this@SessionRun)
                    ownsPhone = true
                }
                turn.call(name, arguments)
            }
        }, callbacks)
        val events = TurnEvents(turn)

        // Only after all callbacks have stopped. The next session may reuse the
        // same Android screen as soon as this owner releases the lease.
        fun releasePhone() {
            if (ownsPhone) phoneScreen.unlock(this)
        }

        suspend fun approve(params: JsonObject): Boolean {
            val title = params.text("toolName") ?: return false
            val detail = events.arguments(params.text("callId")) ?: params.text("reason") ?: return false
            if (detail.isBlank() || detail.length > 4000) return false
            return binding.turn.approve(ConfirmationRequest(IrrevAction.other, title, detail, null, "DeepSeek Harness"))
        }
    }

    /** Correlates the Android run with the SDK's durable user-message receipt. */
    private class TurnEvents(private val turn: ExternalTurn) {
        private var modelTurn: Int? = null
        private var requestId: String? = null
        private var requestedTurn: Int? = null
        private var end: String? = null
        private val opening = mutableListOf<JsonObject>()
        private val toolArguments = HashMap<String, String>()
        private val answer = StringBuilder()

        @Synchronized fun accept(event: JsonObject) {
            val type = event.text("type") ?: return
            val data = event["data"] as? JsonObject ?: return
            if (type == "tool/call") {
                val id = data.text("callId")
                val arguments = data.text("arguments")
                if (id != null && arguments != null) toolArguments[id] = arguments
                val name = data.text("name").orEmpty()
                // Phone MCP calls already produce a real Activity through the action recorder.
                if (name.isNotEmpty() && !name.startsWith("mcp__")) {
                    turn.activity(name, summarize(name, arguments), false)
                }
            }
            if (type !in tracked) return
            if (requestId == null) {
                opening += event
                return
            }
            applyEvent(type, data)
        }

        private fun summarize(name: String, arguments: String?): String {
            val json = arguments?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
            val pick = when (name) {
                "bash" -> json?.text("command")
                "read", "write", "edit" -> json?.text("file_path") ?: json?.text("path")
                "grep", "glob" -> json?.text("pattern") ?: json?.text("path")
                else -> null
            } ?: json?.values?.firstOrNull { it is JsonPrimitive && it.isString && it.content.isNotBlank() }
                ?.jsonPrimitive?.content
            return pick?.lineSequence()?.firstOrNull()?.trim()?.take(160).orEmpty()
        }

        @Synchronized fun correlate(messageId: String) {
            requestId = messageId
            for (event in opening) applyEvent(checkNotNull(event.text("type")), event["data"]!!.jsonObject)
            opening.clear()
        }

        private fun applyEvent(type: String, data: JsonObject) {
            when (type) {
                "turn/start" -> modelTurn = (data["turn"] as? JsonPrimitive)?.intOrNull
                "user/message" -> if (data.text("id") == requestId) requestedTurn = modelTurn
                "assistant/message" -> if (data["turn"]?.jsonPrimitive?.intOrNull == requestedTurn && requestedTurn != null) {
                    val message = data["message"] as? JsonObject ?: return
                    val text = (message["content"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                        .filter { it.text("type") == "text" }.mapNotNull { it.text("text") }.joinToString("")
                    if (text.isNotBlank()) {
                        if (answer.isNotEmpty()) answer.append("\n\n")
                        turn.preview(answer.append(text).toString())
                    }
                }
                "turn/end" -> {
                    if (requestedTurn != null && data["turn"]?.jsonPrimitive?.intOrNull == requestedTurn) {
                        end = (data["reason"] as? JsonObject)?.text("kind")
                    }
                    modelTurn = null
                }
            }
        }

        @Synchronized fun arguments(callId: String?): String? = callId?.let(toolArguments::get)

        @Synchronized fun result(): TaskState {
            val text = answer.toString()
            return when (end) {
                "aborted" -> TaskState.Cancelled
                "completed" -> if (text.isBlank()) TaskState.Failed("Harness returned no answer.", FailKind.Model)
                    else TaskState.Succeeded(text, verified = false, reviewed = false)
                else -> TaskState.Failed(text.ifBlank { "Harness stopped before completing the request." }, FailKind.Model)
            }
        }
    }

    companion object {
        private const val TAG = "HarnessHost"
        private const val STDERR_LOG = "host-stderr.log"
        private const val STDERR_LOG_PREVIOUS = "host-stderr.1.log"
        private const val STDERR_LOG_LIMIT = 512L * 1024
        private const val STDERR_ROTATE_BYTES = 256L * 1024
        private const val STDERR_MIRROR_LIMIT = 200
        private const val STDERR_MIRROR_LENGTH = 400
        private val STDERR_MIRROR = Regex("(?i)sandbox|abwrap|deckrun|deck-android|uncaught|unhandled")
        private val SESSION_IDENTIFIER = Regex("[a-zA-Z0-9_-]{1,128}")
        @Volatile private var instance: HarnessSdkSessionHost? = null
        private val tracked = setOf("turn/start", "user/message", "assistant/message", "turn/end")

        fun get(context: Context): HarnessSdkSessionHost = instance ?: synchronized(this) {
            instance ?: HarnessSdkSessionHost(context.applicationContext).also { instance = it }
        }
    }
}

/** Deck renders attachments relative to each workspace. The shared SDK sees its actual directory. */
internal fun harnessAttachmentPaths(prompt: String, cwd: String): String {
    val inbox = "/workspace/inbox/"
    return prompt.lineSequence().joinToString("\n") { line ->
        val attachment = AttachmentLines.parse(line).files.singleOrNull()
        if (attachment == null || !attachment.first.startsWith(inbox)) line
        else AttachmentLines.line("$cwd/inbox/${attachment.first.removePrefix(inbox)}", attachment.second)
    }
}

private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull
