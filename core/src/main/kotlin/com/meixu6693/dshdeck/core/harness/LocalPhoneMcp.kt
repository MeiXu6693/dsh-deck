package com.meixu6693.dshdeck.core.harness

import com.meixu6693.dshdeck.core.agent.ExternalTurn
import com.meixu6693.dshdeck.core.model.ToolSpec
import com.meixu6693.dshdeck.core.remote.HttpRequest
import com.meixu6693.dshdeck.core.remote.HttpResponse
import com.meixu6693.dshdeck.core.remote.MiniHttpServer
import com.meixu6693.dshdeck.core.safety.gate.ConfirmationRequest
import com.meixu6693.dshdeck.core.screen.uistate.APP_IN_USE_BY_OTHER_TASK
import com.meixu6693.dshdeck.core.tool.ToolExecution
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withContext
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
    private val trackHandoff: ((String, String) -> AutoCloseable?)? = null,
    private val claimPhone: ((String) -> AutoCloseable?)? = null,
    /** 被别的会话占着时的等待入口：挂起直到占用者释放或用户同意强行接管。 */
    private val awaitPhone: (suspend (String) -> AutoCloseable?)? = null,
    private val onError: (Throwable) -> Unit = {},
    private val phoneGeneration: (() -> Long?)? = null,
    /** Supplied by the Web host only. SDK settings and phone endpoints use distinct bindings. */
    private val ownsPhone: ((String, String, Long) -> Boolean)? = null,
    private val updatePhoneTurnGeneration: ((String, String, Long, Boolean) -> Boolean)? = null,
    private val terminalStatus: (() -> JsonObject)? = null,
    private val availableWebTools: () -> Set<String> = { PhoneCapabilities.webTools },
    private val needsAccessibility: () -> Boolean = { false },
    private val scheduledTools: (() -> List<ToolSpec>)? = null,
    private val resolve: (String?) -> Binding?,
) : AutoCloseable {
    data class Binding(val turn: ExternalTurn, val scope: CoroutineScope)

    constructor(turn: ExternalTurn, scope: CoroutineScope, gateTakeover: Boolean = false) :
        this(gateTakeover = gateTakeover, resolve = { Binding(turn, scope) })

    private val waitingSlots = Semaphore(4)
    private val waitingSessions = ConcurrentHashMap.newKeySet<String>()
    private val pending = ConcurrentHashMap<Pair<String, JsonElement>, Job>()
    // A cancel notification can arrive before the tools/call request it refers
    // to has registered its Job. Remember the bounded set of those early
    // cancels so the call fails closed instead of running to its timeout.
    private val earlyCancels = ConcurrentHashMap<Pair<String, JsonElement>, Long>()
    private val token = ByteArray(32).also(SecureRandom()::nextBytes).let {
        Base64.getUrlEncoder().withoutPadding().encodeToString(it)
    }
    val authorization = "Bearer $token"
    private val server = MiniHttpServer(
        InetSocketAddress("127.0.0.1", 0), ::handle,
        maxConnections = 12, onError = onError, keepAlive = false,
        opensSse = ::streamsToolsCall,
        onSseDisconnect = ::cancelDisconnected,
    )
    val url: String get() = "http://127.0.0.1:${server.port}/mcp"

    val descriptor: JsonObject get() = buildJsonObject {
        put("type", "http")
        put("name", serviceName)
        put("url", url)
        putJsonArray("headers") {
            add(buildJsonObject { put("name", "Authorization"); put("value", authorization) })
        }
    }

    private val web get() = updatePhoneTurnGeneration != null
    @Volatile private var turn: PhoneCallLedger? = null

    @Synchronized
    private fun updateTurn(session: String, token: String, generation: Long, acquire: Boolean): Boolean {
        if (updatePhoneTurnGeneration?.invoke(session, token, generation, acquire) != true) return false
        val current = turn
        if (!acquire) {
            if (current?.session == session && current.token == token) turn = null
        } else if (current?.session != session || current.token != token || current.generation != generation) {
            turn = PhoneCallLedger(session, token, generation)
        }
        return true
    }

    init { server.start() }

    private fun handle(req: HttpRequest): HttpResponse {
        if (!MessageDigest.isEqual(authorization.toByteArray(), req.header("authorization").orEmpty().toByteArray()))
            return HttpResponse.empty(401)
        val signed = PhoneRequestSignature.verify(authorization, req.body, req.header(PhoneRequestSignature.HEADER))
        if (signed == false || (web && signed != true)) return HttpResponse.empty(401)
        if (req.path != "/mcp") return HttpResponse.empty(404)
        if (req.method != "POST") return HttpResponse.empty(405)
        val msg = runCatching { Json.parseToJsonElement(req.body.decodeToString()) as? JsonObject }.getOrNull()
            ?: return HttpResponse.empty(400)
        if (msg["jsonrpc"] != JsonPrimitive("2.0")) return HttpResponse.empty(400)
        val params = msg["params"] as? JsonObject ?: JsonObject(emptyMap())
        val method = (msg["method"] as? JsonPrimitive)?.contentOrNull
        val sessionId = req.header("x-deck-session")
        val id = msg["id"] ?: run {
            if (sessionId != null && method == "notifications/cancelled") {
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
        val epoch = phoneGeneration?.invoke()
        val offered = when {
            phoneGeneration != null && epoch == null -> emptyList()
            directCall == null && binding != null -> binding.turn.tools
            sessionId == null -> emptyList()
            else -> scheduledTools?.invoke() ?: unboundTools
        }
        val available = if (web) availableWebTools().intersect(PhoneCapabilities.webTools) else emptySet()
        val tools = if (web) offered.filter { it.name in available } else offered
        val result = when (method) {
            "initialize" -> buildJsonObject {
                put("protocolVersion", "2025-06-18")
                putJsonObject("serverInfo") { put("name", serviceName); put("version", "1") }
                putJsonObject("capabilities") { putJsonObject("tools") { put("listChanged", false) } }
            }
            "ping" -> JsonObject(emptyMap())
            "deck/claimTurn", "deck/releaseTurn" -> {
                val token = (params["token"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                if (sessionId == null || !web ||
                    token.isNullOrBlank() || token.length > 64
                ) return rpc(id, "error", buildJsonObject { put("code", -32602); put("message", "Invalid phone turn") })
                if (method == "deck/claimTurn" && phoneGeneration != null && epoch == null)
                    return phoneError(id, "phone_plugin_disabled")
                val acquire = method == "deck/claimTurn"
                val generation = epoch ?: 0L
                if (updateTurn(sessionId, token, generation, acquire)) {
                    JsonObject(emptyMap())
                } else toolResult(phoneInUse())
            }
            "tools/list" -> buildJsonObject {
                val offered = when (req.header("x-deck-tool-scope")) {
                    "automatic" -> tools.filterNot { it.name in USER_WAIT_TOOLS }
                    "user" -> tools.filter { it.name in USER_WAIT_TOOLS }
                    else -> tools
                }
                putJsonArray("tools") {
                    for (tool in offered) add(buildJsonObject {
                        put("name", tool.name)
                        put("description", tool.description)
                        put("inputSchema", Json.parseToJsonElement(tool.parametersJsonSchema))
                    })
                }
            }
            "phone/capabilities" -> return rpc(id, "result", PhoneCapabilities.payload(
                tools.map { it.name },
                terminal = if (web && sessionId != null) runCatching { terminalStatus?.invoke() }.getOrNull() else null,
                // A node's SET_TEXT replaces its entire value. It cannot promise cursor insertion.
                focusedTextInsertion = web && !PhoneCapabilities.isBasicControl(available),
                needsAccessibility = web && sessionId != null && epoch != null && needsAccessibility(),
            ))
            "tools/call" -> {
                if (phoneGeneration != null && epoch == null) return phoneError(id, "phone_plugin_disabled")
                val takeover = UserTakeover.generation
                val owner = turn?.takeIf { it.session == sessionId && it.generation == (epoch ?: 0L) }
                val meta = params["_meta"] as? JsonObject
                if (web != (meta != null) || ("_meta" in params && meta == null) ||
                    (meta != null && "targetValidation" in meta)) return phoneError(id, "invalid_arguments")
                // New providers echo the claim in the signed body. A delayed request must not
                // acquire a different turn merely because the interactive session was reused.
                if (meta != null && "turnToken" in meta && (owner == null || meta["turnToken"] != JsonPrimitive(owner.token)))
                    return phoneError(id, PhoneErrorCodes.PERMISSION_CHANGED)
                val androidUse = meta != null
                val callId = (meta?.get("callId") as? JsonPrimitive)?.takeIf { it.isString }?.content
                if (web && (callId == null || !PhoneCallLedger.CALL_ID.matches(callId)))
                    return phoneError(id, "invalid_arguments")
                val selection = meta?.get("cuaApplicationId")
                if (selection != null && (!androidUse || selection !is JsonPrimitive || !selection.isString ||
                        !Regex("[0-9a-f]{64}").matches(selection.content))) return phoneError(id, "invalid_arguments")
                val expectedRaw = meta?.get("androidUse") as? JsonObject
                val expected = if (expectedRaw != null) AndroidUseMetadata.parseRequest(expectedRaw) else null
                if (meta?.containsKey("androidUse") == true && expected == null)
                    return rpc(id, "result", toolResult(failure("invalid_arguments", "Expected androidUse window metadata is invalid.")))
                val name = (params["name"] as? JsonPrimitive)?.contentOrNull
                if (web && name in PhoneCapabilities.appTools && selection == null)
                    return phoneError(id, PhoneErrorCodes.PERMISSION_CHANGED)
                // Capture ownership at admission. A later turn on the same session must
                // never validate a request that has been waiting since a prior turn.
                if (web && ((name in USER_WAIT_TOOLS) != (req.header("x-deck-tool-scope") == "user")))
                    return phoneError(id, "invalid_arguments")
                val ownsActive = {
                    !web || (owner != null && turn === owner &&
                        ownsPhone?.invoke(owner.session, owner.token, owner.generation) == true)
                }
                val captureWindow = androidUse && (name == "phone_observe" || name == "phone_screenshot")
                // Basic control exposes observe solely for DSH's verified-window capture path.
                if (web && name == "phone_observe" && PhoneCapabilities.isBasicControl(available) &&
                    (expected == null || meta?.get("captureOnly") != JsonPrimitive(true)))
                    return phoneError(id, "phone_metadata_unavailable")
                if (meta != null && "captureOnly" in meta &&
                    (!captureWindow || expected == null || meta["captureOnly"] != JsonPrimitive(true)))
                    return phoneError(id, "invalid_arguments")
                val windowOnly = meta?.get("windowOnly")
                if (windowOnly != null && (!web || selection == null || name != "phone_list_elements" ||
                        windowOnly != JsonPrimitive(true))) return phoneError(id, "invalid_arguments")
                val refSystemInput = meta?.get("refSystemInput")
                // 旧版 Android Use 兼容，停止支持 CUA Dev.6 后可移除 invokeOnly。
                val nativeAction = meta?.get("nativeAction")
                    ?: if (meta?.get("invokeOnly") == JsonPrimitive(true)) JsonPrimitive("ACTION_CLICK") else null
                if (nativeAction != null && (refSystemInput != JsonPrimitive(false) ||
                        nativeAction !is JsonPrimitive || !nativeAction.isString ||
                        nativeAction.content !in setOf("ACTION_CLICK", "ACTION_CONTEXT_CLICK", "ACTION_LONG_CLICK")))
                    return phoneError(id, "invalid_arguments")
                if (refSystemInput != null && (name != "phone_tap" || selection == null || expected == null ||
                        (refSystemInput != JsonPrimitive(true) && refSystemInput != JsonPrimitive(false))))
                    return phoneError(id, "invalid_arguments")
                val admission = PhoneCallAdmission(owner?.token, {
                    ownsActive() && (phoneGeneration == null || phoneGeneration.invoke() == epoch) &&
                        (!web || name in available && name in availableWebTools()) &&
                        (!gateTakeover || (UserTakeover.generation == takeover && !UserTakeover.isActive()))
                }, expected, androidUse, captureWindow,
                    cuaApplicationId = (selection as? JsonPrimitive)?.content,
                    windowOnly = windowOnly != null,
                    refSystemInput = refSystemInput?.let { it == JsonPrimitive(true) },
                    nativeAction = (nativeAction as? JsonPrimitive)?.content,
                    captureOnly = captureWindow && expected != null && (name == "phone_screenshot" || meta?.get("captureOnly") == JsonPrimitive(true)),
                )
                if (androidUse && !admission.valid()) return phoneError(id, "phone_permission_changed")
                if (androidUse && expected == null && (name in PhoneCapabilities.inputs || name == "phone_screenshot"))
                    return phoneError(id, "phone_metadata_unavailable")
                val args = params["arguments"] as? JsonObject ?: JsonObject(emptyMap())
                if (name == null || tools.none { it.name == name } ||
                    (params.containsKey("arguments") && params["arguments"] !is JsonObject))
                    return rpc(id, "error", buildJsonObject { put("code", -32602); put("message", "Invalid tool call") })
                if (refSystemInput != null && (args["ref"] !is JsonPrimitive || args["snapshotId"] !is JsonPrimitive ||
                        args["clicks"] != JsonPrimitive(1) || "x" in args || "y" in args))
                    return phoneError(id, "invalid_arguments")
                suspend fun activeBinding(): Binding? = binding ?: sessionId?.let {
                    try {
                        awaitBinding(it)
                    } catch (failure: CancellationException) {
                        throw failure
                    } catch (_: Exception) {
                        null
                    }
                }
                // 就地绑定：带会话的调用一进来就把该会话的 Android turn 建好（复用
                // WebPhoneTurns/TaskService 的生产者）；建不出来立即回
                // phone_unavailable_for_session，不让宿主等到自己的传输层超时。
                // directCall（设置端点）不预绑定：它只在授权回调里借用 turn。
                val prebound = if (directCall == null && sessionId != null) {
                    try {
                        runBlocking { activeBinding() }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (problem: Exception) {
                        onError(problem)
                        null
                    }
                } else null
                if (directCall == null && sessionId != null && prebound == null)
                    return rpc(id, "result", toolResult(failure("phone_unavailable_for_session")))
                var claim = if (sessionId != null && claimPhone != null) claimPhone.invoke(sessionId) else null
                // 被别的会话占着：不拒绝，进执行块挂起等待（占用者释放或用户点「强行接管」，无超时）。
                val needsClaim = sessionId != null && claimPhone != null && claim == null
                val waitsForUser = name in USER_WAIT_TOOLS
                if (waitsForUser && !waitingSlots.tryAcquire()) {
                    claim?.close()
                    return rpc(id, "result", toolResult(failure("too_many_pending_user_requests")))
                }
                val phoneSession = sessionId?.takeIf { serviceName == "deck_phone" }
                val waitingConflict = phoneSession != null &&
                    (if (waitsForUser) !waitingSessions.add(phoneSession) else phoneSession in waitingSessions)
                if (waitingConflict) {
                    if (waitsForUser) waitingSlots.release()
                    claim?.close()
                    val waiting = ToolExecution(buildJsonObject {
                        put("ok", false)
                        put("error", "phone_waiting_for_user")
                        put("retryable", false)
                        put("executed", false)
                        put("message", "Wait for the current hand_to_user call to return before using the phone.")
                    })
                    return rpc(id, "result", toolResult(waiting))
                }
                val execution = try {
                    runBlocking {
                        val callKey = sessionId?.let { it to id }
                        val lifetime = coroutineContext[Job]!!
                        if (callKey != null && pending.putIfAbsent(callKey, lifetime) != null)
                            return@runBlocking failure("duplicate_phone_request")
                        try {
                            if (callKey != null && earlyCancels.remove(callKey) != null) lifetime.cancel()
                            ensureActive()
                            if (needsClaim) {
                                claim = sessionId?.let { awaitPhone?.invoke(it) }
                                if (claim == null)
                                    return@runBlocking failure(
                                        "phone_in_use",
                                        "Another session is using the phone. Wait for it to finish, or take over the secondary screen.",
                                    )
                            }
                            if (sessionId != null && gateTakeover && UserTakeover.awaitRelease()) {
                                return@runBlocking failure(
                                    "phone_in_use",
                                    "The phone is being used right now. Observe the screen before requesting another action.",
                                )
                            }
                            if (directCall != null && sessionId != null) {
                                return@runBlocking directCall.invoke(name, args) {
                                    activeBinding()?.let { active ->
                                        object : ExternalTurn by active.turn {
                                            override suspend fun approve(request: ConfirmationRequest): Boolean {
                                                val approval = active.scope.async { active.turn.approve(request) }
                                                return try { approval.await() } finally { approval.cancel() }
                                            }
                                        }
                                    }
                                }
                            }
                            val active = prebound ?: activeBinding()
                            // 不要再拿回合开始时的工具快照判定：手机工具可能在本回合开始后才挂上，
                            // 快照里没有它们并不代表这个会话无权调用。工具名合法性已在上面的 tools 校验过。
                            if (active == null)
                                return@runBlocking failure("phone_unavailable_for_session")
                            val registration = if (name == "hand_to_user" && sessionId != null &&
                                req.header("x-deck-tool-scope") == "user" && trackHandoff != null
                            ) {
                                val callId = (id as? JsonPrimitive)?.takeIf { it.isString }?.content
                                if (callId.isNullOrBlank() || callId.length > 256)
                                    return@runBlocking failure("invalid_handoff_id")
                                trackHandoff.invoke(sessionId, callId)
                                    ?: return@runBlocking failure("handoff_already_pending")
                            } else null
                            registration.use {
                                // Web callers get the occupancy result immediately instead of waiting and reopening the app.
                                val arguments = if (claimPhone != null && name == "phone_launch_app" && "wait" in args)
                                    JsonObject(args - "wait") else args
                                val call = active.scope.async(admission) {
                                    if (!admission.valid()) return@async failure("phone_permission_changed")
                                    if (owner == null || callId == null || name !in PhoneCapabilities.actions)
                                        return@async active.turn.call(name, arguments)
                                    if (!owner.reserve(callId)) return@async failure(PhoneErrorCodes.EXECUTION_UNCONFIRMED)
                                    active.turn.call(name, arguments).also { owner.completed(callId, it) }
                                }
                                try { call.await() } finally {
                                    withContext(NonCancellable) { call.cancelAndJoin() }
                                }
                            }
                        } finally {
                            if (callKey != null) pending.remove(callKey, lifetime)
                        }
                    }
                } catch (_: CancellationException) {
                    return rpc(id, "error", buildJsonObject {
                        put("code", -32800)
                        put("message", "Request cancelled")
                    })
                } catch (problem: Exception) {
                    onError(problem)
                    failure("deck_mcp_internal_error", "The Deck MCP request failed inside Android. Report the failure to the user.")
                } finally {
                    if (waitsForUser) {
                        if (phoneSession != null) waitingSessions.remove(phoneSession)
                        waitingSlots.release()
                    }
                    claim?.close()
                }
                val occupied = serviceName == "deck_phone" && listOf("error", "reason").any {
                    execution.content[it] == JsonPrimitive(APP_IN_USE_BY_OTHER_TASK)
                }
                toolResult(if (occupied) phoneInUse() else execution)
            }
            else -> return rpc(id, "error", buildJsonObject { put("code", -32601); put("message", "Unknown method") })
        }
        return rpc(id, "result", result)
    }

    /** 只有手机端点、且客户端声明接受 text/event-stream 的 tools/call 才走 SSE 保活。 */
    private fun streamsToolsCall(request: HttpRequest): Boolean {
        if (directCall != null || serviceName != "deck_phone") return false
        if (request.header("accept")?.contains("text/event-stream") != true) return false
        val body = runCatching { Json.parseToJsonElement(request.body.decodeToString()) as? JsonObject }.getOrNull() ?: return false
        return body["method"] == JsonPrimitive("tools/call")
    }

    /** 心跳写失败说明对面已经断开:取消还在等授权的调用,避免没人收结果时继续执行。 */
    private fun cancelDisconnected(request: HttpRequest) {
        val session = request.header("x-deck-session") ?: return
        val body = runCatching { Json.parseToJsonElement(request.body.decodeToString()) as? JsonObject }.getOrNull() ?: return
        val id = body["id"] ?: return
        pending.remove(session to id)?.cancel()
    }

    private fun failure(code: String, message: String? = null) = ToolExecution(buildJsonObject {
        put("ok", false)
        put("error", code)
        message?.let { put("message", it) }
    })

    private fun phoneInUse() = ToolExecution(buildJsonObject {
        put("ok", false)
        put("error", "phone_in_use_by_other_session")
        put("retryable", false)
        put("executed", false)
        put("message", "Another session is using the phone. Stop the phone part and tell the user. Do not retry or switch tools until the user asks again.")
    })

    private fun describeError(content: JsonObject): JsonObject {
        val error = (content["error"] as? JsonPrimitive)?.contentOrNull
        val lost = (error == PhoneErrorCodes.PERMISSION_CHANGED || error == PhoneErrorCodes.SETUP_REQUIRED) &&
            needsAccessibility()
        return PhoneErrorCatalog.enrich(if (lost) JsonObject(content +
            ("reason" to JsonPrimitive(PhoneCapabilities.ACCESSIBILITY_DISCONNECTED))) else content)
    }

    private fun toolResult(execution: ToolExecution) = buildJsonObject {
        val normalized = PhoneErrorCodes.normalizeContent(execution.content)
        val androidUse = normalized["_androidUse"] as? JsonObject
        val content = describeError(
            if (androidUse != null) JsonObject(normalized - "_androidUse") else normalized,
        )
        put("isError", content["ok"] == JsonPrimitive(false))
        putJsonArray("content") {
            add(buildJsonObject { put("type", "text"); put("text", content.toString()) })
            for (image in execution.images) add(buildJsonObject {
                put("type", "image")
                put("data", Base64.getEncoder().encodeToString(image))
                put("mimeType", "image/png")
            })
        }
        if (androidUse != null) putJsonObject("structuredContent") {
            put("androidUse", androidUse)
        }
    }

    private fun phoneError(id: JsonElement, error: String) = rpc(id, "result", buildJsonObject {
        put("isError", true)
        putJsonArray("content") {
            add(buildJsonObject {
                put("type", "text")
                put("text", describeError(
                    buildJsonObject { put("ok", false); put("error", error) },
                ).toString())
            })
        }
    })

    private fun rpc(id: JsonElement, key: String, value: JsonObject) = HttpResponse.json(200, buildJsonObject {
        put("jsonrpc", "2.0"); put("id", id); put(key, value)
    }.toString())

    private companion object {
        val USER_WAIT_TOOLS = setOf("hand_to_user")
    }

    override fun close() {
        turn = null
        pending.values.forEach { it.cancel() }
        server.stop()
    }
}
