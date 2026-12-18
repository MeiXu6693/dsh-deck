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
    /** 租约快照（谁占着、谁在等），给插件渲染会话内请求框。 */
    private val leaseState: (() -> JsonObject)? = null,
    /** 用户点了「强行接管」：参数是等待中的 DSH 会话 id。 */
    private val preemptSession: ((String) -> Boolean)? = null,
    private val updatePhoneTurn: ((String, String, Boolean) -> Boolean)? = null,
    private val onError: (Throwable) -> Unit = {},
    private val phoneGeneration: (() -> Long?)? = null,
    private val updateWebTask: ((String, String, Boolean) -> Unit)? = null,
    private val webTask: ((String) -> String?)? = null,
    /** Optional ownership re-check with the turn token and settings generation. */
    private val ownsPhone: ((String, String, Long) -> Boolean)? = null,
    /** Optional generation-aware claim/release callback; falls back to updatePhoneTurn. */
    private val updatePhoneTurnGeneration: ((String, String, Long, Boolean) -> Boolean)? = null,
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

    init { server.start() }

    val descriptor: JsonObject get() = buildJsonObject {
        put("type", "http")
        put("name", serviceName)
        put("url", url)
        putJsonArray("headers") {
            add(buildJsonObject { put("name", "Authorization"); put("value", authorization) })
        }
    }

    /** 幂等表：插件安全重试复用同一个 callId 时回放结果，避免动作执行两遍。 */
    private val ledger = PhoneCallLedger()
    private val activeTokens = ConcurrentHashMap<String, String>()

    private fun handle(req: HttpRequest): HttpResponse {
        if (!MessageDigest.isEqual(authorization.toByteArray(), req.header("authorization").orEmpty().toByteArray()))
            return HttpResponse.empty(401)
        // 签名为可选升级：带签名必须对，未带签名仍按 token 放行（兼容旧插件）。
        if (PhoneRequestSignature.verify(authorization, req.body, req.header(PhoneRequestSignature.HEADER)) == false)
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
            if (sessionId != null && method == "notifications/deck-phone-task" && updateWebTask != null) {
                val task = (params["task"] as? JsonPrimitive)?.contentOrNull
                val active = params["active"]
                if (task != null && task.length in 1..128 && (active == JsonPrimitive(true) || active == JsonPrimitive(false))) {
                    updateWebTask.invoke(sessionId, task, active == JsonPrimitive(true))
                }
            }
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
        val tools = if (directCall == null) binding?.turn?.tools ?: unboundTools.takeIf { sessionId != null }.orEmpty()
            else unboundTools.takeIf { sessionId != null }.orEmpty()
        val result = when (method) {
            "initialize" -> buildJsonObject {
                put("protocolVersion", "2025-06-18")
                putJsonObject("serverInfo") { put("name", serviceName); put("version", "1") }
                putJsonObject("capabilities") { putJsonObject("tools") { put("listChanged", false) } }
            }
            "ping" -> JsonObject(emptyMap())
            "deck/claimTurn", "deck/releaseTurn" -> {
                val token = (params["token"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                if (sessionId == null || (updatePhoneTurn == null && updatePhoneTurnGeneration == null) ||
                    token.isNullOrBlank() || token.length > 64
                ) return rpc(id, "error", buildJsonObject { put("code", -32602); put("message", "Invalid phone turn") })
                if (method == "deck/claimTurn" && phoneGeneration != null && epoch == null)
                    return phoneError(id, "phone_plugin_disabled")
                val acquire = method == "deck/claimTurn"
                val generation = epoch ?: 0L
                val accepted = updatePhoneTurnGeneration?.invoke(sessionId, token, generation, acquire)
                    ?: updatePhoneTurn?.invoke(sessionId, token, acquire) == true
                if (accepted) {
                    if (acquire) activeTokens[sessionId] = token else activeTokens.remove(sessionId, token)
                    JsonObject(emptyMap())
                } else toolResult(phoneInUse())
            }
            "deck/leaseState" ->
                leaseState?.invoke() ?: buildJsonObject { put("ok", false); put("error", "lease_unavailable") }
            "deck/preempt" -> {
                val target = (params["session"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                if (preemptSession == null || target.isNullOrBlank() || target.length > 128)
                    return rpc(id, "error", buildJsonObject { put("code", -32602); put("message", "Invalid preempt target") })
                if (preemptSession.invoke(target)) JsonObject(emptyMap())
                else toolResult(failure("not_waiting", "That session is not waiting for the phone."))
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
            "phone/capabilities" -> return rpc(id, "result", PhoneCapabilities.payload(tools.map { it.name }))
            "tools/call" -> {
                if (phoneGeneration != null && epoch == null) return phoneError(id, "phone_plugin_disabled")
                val takeover = UserTakeover.generation
                val task = sessionId?.let { webTask?.invoke(it) }
                val meta = params["_meta"] as? JsonObject
                val androidUse = meta?.containsKey("androidUseVersion") == true || meta?.containsKey("androidUse") == true
                if (androidUse && (meta?.get("androidUseVersion") != JsonPrimitive(1) ||
                        PhoneRequestSignature.verify(authorization, req.body, req.header(PhoneRequestSignature.HEADER)) != true))
                    return phoneError(id, "invalid_arguments")
                val selection = meta?.get("cuaApplicationId")
                if (selection != null && (!androidUse || selection !is JsonPrimitive || !selection.isString ||
                        !Regex("[0-9a-f]{64}").matches(selection.content))) return phoneError(id, "invalid_arguments")
                val expectedRaw = meta?.get("androidUse") as? JsonObject
                val expected = if (expectedRaw != null) AndroidUseMetadata.parseRequest(expectedRaw) else null
                if (meta?.containsKey("androidUse") == true && expected == null)
                    return rpc(id, "result", toolResult(failure("invalid_arguments", "Expected androidUse window metadata is invalid.")))
                val name = (params["name"] as? JsonPrimitive)?.contentOrNull
                val targetMode = try {
                    if (meta?.containsKey("targetValidation") == true && !androidUse)
                        throw IllegalArgumentException("targetValidation requires Android Use")
                    PhoneCapabilities.parseTargetMode(meta, name.orEmpty())
                } catch (_: IllegalArgumentException) {
                    return phoneError(id, "invalid_arguments")
                }
                // Capture ownership at admission. A later turn on the same session must
                // never validate a request that has been waiting since a prior turn.
                val admittedToken = sessionId?.let { activeTokens[it] }
                val ownsActive = {
                    if (!androidUse && (admittedToken == null || ownsPhone == null)) true
                    else sessionId != null && admittedToken != null &&
                        activeTokens[sessionId] == admittedToken &&
                        ownsPhone?.invoke(sessionId, admittedToken, epoch ?: 0L) == true
                }
                val captureWindow = androidUse && params["name"] == JsonPrimitive("phone_observe")
                val admission = PhoneCallAdmission(task, {
                    ownsActive() && (phoneGeneration == null || phoneGeneration.invoke() == epoch) &&
                        (!gateTakeover || (UserTakeover.generation == takeover && !UserTakeover.isActive())) &&
                        (webTask == null || sessionId == null || webTask.invoke(sessionId) == task)
                }, expected, androidUse, captureWindow,
                    cuaApplicationId = (selection as? JsonPrimitive)?.content,
                    captureOnly = captureWindow && expected != null && meta?.get("captureOnly") == JsonPrimitive(true),
                    targetMode = targetMode,
                )
                if (androidUse && !admission.valid()) return phoneError(id, "phone_permission_changed")
                if (androidUse && expected == null && name !in setOf("phone_list_apps", "phone_launch_app", "phone_list_elements"))
                    return phoneError(id, "phone_metadata_unavailable")
                val args = params["arguments"] as? JsonObject ?: JsonObject(emptyMap())
                if (name == null || tools.none { it.name == name } ||
                    (params.containsKey("arguments") && params["arguments"] !is JsonObject))
                    return rpc(id, "error", buildJsonObject { put("code", -32602); put("message", "Invalid tool call") })
                val callId = ((params["_meta"] as? JsonObject)?.get("callId") ?: params["callId"])
                    ?.let { (it as? JsonPrimitive)?.contentOrNull }
                    ?.takeIf { PhoneCallLedger.CALL_ID.matches(it) }
                if (callId != null) ledger.replay(callId)?.let { return rpc(id, "result", toolResult(it)) }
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
                                    if (!admission.valid()) failure("phone_permission_changed")
                                    else active.turn.call(name, arguments)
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
                if (callId != null) ledger.remember(callId, execution)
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

    private fun toolResult(execution: ToolExecution) = buildJsonObject {
        val normalized = PhoneErrorCodes.normalizeContent(execution.content)
        val androidUse = normalized["_androidUse"] as? JsonObject
        val content = if (androidUse != null) JsonObject(normalized - "_androidUse") else normalized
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
                put("text", buildJsonObject { put("ok", false); put("error", error) }.toString())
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
        pending.values.forEach { it.cancel() }
        server.stop()
    }
}
