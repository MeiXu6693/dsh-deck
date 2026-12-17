package com.meixu6693.dshdeck.harness

import android.util.Log
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.cap.sandbox.WorkspaceKey
import com.meixu6693.dshdeck.core.agent.ExternalAgent
import com.meixu6693.dshdeck.task.WebPhoneTurns
import com.meixu6693.dshdeck.core.agent.ExternalTurn
import com.meixu6693.dshdeck.core.agent.TaskState
import com.meixu6693.dshdeck.core.agent.harnessPhoneToolSpecs
import com.meixu6693.dshdeck.core.harness.LocalPhoneMcp
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull

/**
 * DSH Web 会话 → Android 工作区/回合 的 phone 工具绑定表。
 *
 * Web profile 里会话由 DSH Web 自己激活，Android 拿不到 AcpClient 那样的 session 事件。
 * 因此绑定只能显式登记：[WebPhoneBridge.attachHost] 在 Web host 启动时登记 host/workspace，
 * 并给出 per-session 的 turn 生产者（[SessionProducer]，由 task 侧的 WebPhoneTurns 实现：
 * 起一个只服务该会话的 TaskService run，RunAssembly 装好手机工具，WebPhoneAgent 接住
 * runExternal 产出的 [ExternalTurn] 并挂起，直到 Web host 关闭会话）。
 *
 * host 侧插件 deck-phone-sessions 在 Web 模式把请求头写成 `<hostId>.<dshSessionId>`。
 * 只有这里登记过的 host/session 才会交给 [LocalPhoneMcp]；未登记、生产者失败或超时都返回 null，
 * LocalPhoneMcp 回结构化错误 `phone_unavailable_for_session`，不做任何静默回退。
 */
internal class WebSessionRegistry private constructor() {

    /** 一个会话对应的 Android 工作区与宿主内目录。 */
    data class Place(val workspace: WorkspaceKey, val cwd: String) {
        init {
            require(cwd.startsWith("/")) { "Web phone cwd must be an absolute sandbox path: $cwd" }
        }
    }

    /** 生产者为一个 DSH 会话产出的 Android turn 及其关闭入口。 */
    class Produced(val turn: ExternalTurn, private val close: () -> Unit = {}) {
        internal fun release() { runCatching(close) }
    }

    /** 会话第一次调用 phone 工具时产出 Android turn；产不出来返回 null，不猜一个 turn 顶上。 */
    fun interface SessionProducer {
        suspend fun open(hostId: String, sessionId: String, place: Place): Produced?
    }

    class Session internal constructor(
        val hostId: String,
        val sessionId: String,
        val place: Place,
        val turn: ExternalTurn,
        val scope: CoroutineScope,
        private val detach: () -> Unit = {},
    ) {
        /** X-Deck-Session 的值：host 前缀让同一进程里的多个 Web host 不会串会话。 */
        val wire: String get() = "$hostId.$sessionId"

        internal fun binding() = LocalPhoneMcp.Binding(turn, scope)

        internal fun release() { runCatching(detach) }
    }

    class Host internal constructor(
        val id: String,
        val place: Place,
        /** 整台 host 共用的固定 turn（旧绑定方式）；按会话产出 turn 的 host 为 null。 */
        val turn: ExternalTurn?,
        val scope: CoroutineScope,
        val producer: SessionProducer?,
        internal val ownsScope: Boolean,
        private val registry: WebSessionRegistry,
    ) : AutoCloseable {
        override fun close() {
            android.util.Log.i("WebSessionRegistry", "removeHost " + id + "\n" + android.util.Log.getStackTraceString(Throwable()))
            registry.removeHost(id)
        }
    }

    private val hosts = ConcurrentHashMap<String, Host>()
    private val sessions = ConcurrentHashMap<String, Session>()
    /** 首调正在生产 turn 的会话：并发的 tools/list、tools/call 共用同一次生产。 */
    private val creating = ConcurrentHashMap<String, Deferred<Produced?>>()
    private val warned = ConcurrentHashMap.newKeySet<String>()
    /** 生产 turn 的作用域独立于请求线程：TaskRun 要装配手机工具，不能被 MCP 请求取消掉。 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 登记一台 Web host 的默认 Android 工作区/turn；之后该 host 的 DSH 会话都用这个 turn。 */
    fun registerHost(
        hostId: String,
        workspace: WorkspaceKey,
        cwd: String,
        turn: ExternalTurn,
        scope: CoroutineScope,
    ): Host {
        require(HOST_ID.matches(hostId)) { "Invalid web host id: $hostId" }
        return register(Host(hostId, Place(workspace, cwd), turn, scope, null, ownsScope = false, registry = this))
    }

    /** 登记一台 Web host 的默认工作区；每个 DSH 会话首次调用 phone 工具时由 [producer] 产出 turn。 */
    fun registerHost(
        hostId: String,
        workspace: WorkspaceKey,
        cwd: String,
        producer: SessionProducer,
    ): Host {
        require(HOST_ID.matches(hostId)) { "Invalid web host id: $hostId" }
        val hostScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        return register(Host(hostId, Place(workspace, cwd), null, hostScope, producer, ownsScope = true, registry = this))
    }

    private fun register(host: Host): Host {
        check(hosts.putIfAbsent(host.id, host) == null) { "Web phone host already registered: ${host.id}" }
        Log.i(TAG, "web phone host ${host.id} -> ${host.place.workspace.wire} (${host.place.cwd})")
        return host
    }

    /** 单独覆盖一个 DSH 会话的绑定；host 必须先登记。 */
    fun registerSession(
        sessionId: String,
        hostId: String,
        workspace: WorkspaceKey,
        cwd: String,
        turn: ExternalTurn,
        scope: CoroutineScope,
    ): Session {
        require(SESSION_ID.matches(sessionId)) { "Invalid DSH session id: $sessionId" }
        val host = hosts[hostId] ?: throw WebPhoneUnboundException(
            "phone_host_unbound",
            "Web phone host $hostId is not registered; call WebPhoneBridge.attachHost first",
        )
        val session = Session(host.id, sessionId, Place(workspace, cwd), turn, scope)
        sessions[session.wire] = session
        return session
    }

    /** LocalPhoneMcp 的同步解析入口：只认已登记 host/session（固定 turn），不创建。 */
    fun resolve(raw: String?): LocalPhoneMcp.Binding? {
        val key = parse(raw) ?: return null
        sessions[key.wire]?.let { return it.binding() }
        val host = hosts[key.hostId] ?: return unbound(key)
        val turn = host.turn ?: return null
        val session = Session(host.id, key.sessionId, host.place, turn, host.scope)
        val existing = sessions.putIfAbsent(key.wire, session)
        val bound = existing ?: session
        if (existing == null) Log.i(TAG, "web session ${key.sessionId} -> ${bound.place.workspace.wire}")
        return bound.binding()
    }

    /**
     * 首次调用 phone 工具时的挂起解析：已登记的直接给绑定，没登记的让 host 的生产者产出
     * 这个会话的 Android turn（一个 DSH 会话一个 TaskRun，复用同一份）。
     */
    suspend fun obtain(raw: String?): LocalPhoneMcp.Binding? {
        val key = parse(raw) ?: return null
        sessions[key.wire]?.let { return it.binding() }
        val host = hosts[key.hostId] ?: return unbound(key)
        val produced = host.turn?.let { Produced(it) } ?: producerTurn(host, key) ?: return unbound(key)
        val session = Session(host.id, key.sessionId, host.place, produced.turn, host.scope, produced::release)
        val existing = sessions.putIfAbsent(key.wire, session)
        if (existing != null) {
            // 并发的首调共享同一个 Produced：已经登记的那份拥有它，这里不放。
            if (existing.turn !== produced.turn) produced.release()
            return existing.binding()
        }
        creating.remove(key.wire)
        Log.i(TAG, "web session ${key.sessionId} -> ${host.place.workspace.wire} (turn produced)")
        return session.binding()
    }

    private suspend fun producerTurn(host: Host, key: Key): Produced? {
        val producer = host.producer ?: return null
        val deferred = creating[key.wire] ?: run {
            val created = scope.async(start = CoroutineStart.LAZY) { producer.open(host.id, key.sessionId, host.place) }
            val winner = creating.putIfAbsent(key.wire, created)
            if (winner != null) winner else created.also { it.start() }
        }
        val produced = try {
            deferred.await()
        } catch (cancelled: CancellationException) {
            if (!currentCoroutineContext().isActive) throw cancelled
            null
        } catch (failure: Exception) {
            Log.w(TAG, "web phone turn production failed for ${key.wire}", failure)
            null
        }
        if (produced == null) creating.remove(key.wire, deferred)
        return produced
    }

    /** Android 侧显式取绑定：未登记时抛带稳定 code 的异常，而不是猜一个 turn。 */
    fun requireBinding(raw: String?): LocalPhoneMcp.Binding = resolve(raw) ?: throw WebPhoneUnboundException(
        "phone_session_unbound",
        "No Android workspace/turn is bound to DSH web session ${raw.orEmpty()}",
    )

    /** 已登记的会话（诊断用）。 */
    fun snapshot(): List<Session> = sessions.values.sortedBy { it.wire }

    private fun removeHost(hostId: String) {
        val host = hosts.remove(hostId) ?: return
        sessions.values.filter { it.hostId == hostId }.forEach { it.release() }
        sessions.values.removeAll { it.hostId == hostId }
        creating.keys.filter { it.startsWith("$hostId.") }.forEach { wire -> creating.remove(wire)?.cancel() }
        warned.removeAll { it.startsWith("$hostId.") }
        if (host.ownsScope) host.scope.cancel()
    }

    private fun unbound(key: Key): LocalPhoneMcp.Binding? {
        if (warned.add(key.wire)) {
            Log.w(TAG, "phone request for unbound web session ${key.wire}; no turn was produced")
        }
        return null
    }

    private data class Key(val hostId: String, val sessionId: String) {
        val wire: String get() = "$hostId.$sessionId"
    }

    private fun parse(raw: String?): Key? {
        val wire = raw?.trim().orEmpty()
        if (wire.length !in 4..256) return null
        val dot = wire.indexOf('.')
        if (dot <= 0 || dot == wire.length - 1) return null
        val hostId = wire.substring(0, dot)
        val sessionId = wire.substring(dot + 1)
        if (!HOST_ID.matches(hostId) || !SESSION_ID.matches(sessionId)) return null
        return Key(hostId, sessionId)
    }

    companion object {
        private const val TAG = "DeckWebPhone"
        private val HOST_ID = Regex("[0-9a-f]{16,64}")
        private val SESSION_ID = Regex("[a-zA-Z0-9_-]{1,128}")
        private val random = SecureRandom()
        private val instance = WebSessionRegistry()

        fun get(): WebSessionRegistry = instance

        fun newHostId(): String = ByteArray(16).also(random::nextBytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }
}

/**
 * 接住 task 侧为某个 DSH Web 会话产出的 [ExternalTurn]：登记进 [WebSessionRegistry] 后挂起，
 * 直到 Web host 关闭该会话。产出前会话已超时/关闭时返回 [TaskState.Cancelled]，不静默换 turn。
 */
internal class WebPhoneAgent(private val attach: suspend (ExternalTurn) -> Boolean) : ExternalAgent {
    override suspend fun run(turn: ExternalTurn): TaskState {
        if (!attach(turn)) return TaskState.Cancelled
        awaitCancellation()
    }
}

/** 缺绑定时 Android 侧拿到的稳定错误。 */
internal class WebPhoneUnboundException(val code: String, message: String) : IllegalStateException(message)

/**
 * Web profile 的 phone MCP 端点。
 *
 * HarnessHost 在启动 Web host 前创建它，把 [environment] 注入宿主；宿主里的 DSH Web 会话
 * 通过 deck-phone-sessions 挂上 per-session MCP client，请求头带 `<hostId>.<sessionId>`。
 * host/workspace 在启动时用 [attachHost] 登记，每个会话首次调用 phone 工具时由生产者产出 turn；
 * 旧的 [bindHost] / [bindSession] 仍可用（WebShell 明确拿到 turn 时）。
 */
internal class WebPhoneBridge private constructor(
    val hostId: String,
    private val registry: WebSessionRegistry,
    private val endpoint: LocalPhoneMcp,
) : AutoCloseable {
    private var host: WebSessionRegistry.Host? = null

    val environment: Map<String, String> = mapOf(
        "DECK_PHONE_MCP_URL" to endpoint.url,
        "DECK_PHONE_MCP_AUTH" to endpoint.authorization,
        "DECK_SESSION_PHONE_MCP" to "1",
        "DECK_WEB_PHONE_BINDING" to "1",
        "DECK_WEB_HOST_ID" to hostId,
    )

    /** Web host 启动时登记 host/workspace；会话的 turn 由 [producer] 在首次 phone 调用时产出。 */
    fun attachHost(
        workspace: WorkspaceKey,
        cwd: String,
        producer: WebSessionRegistry.SessionProducer,
    ): WebSessionRegistry.Host {
        host?.close()
        return registry.registerHost(hostId, workspace, cwd, producer).also { host = it }
    }

    /** 整台 Web host 的默认绑定；同一 host 的 DSH 会话共用这个 workspace/turn。 */
    fun bindHost(
        workspace: WorkspaceKey,
        cwd: String,
        turn: ExternalTurn,
        scope: CoroutineScope,
    ): WebSessionRegistry.Host {
        host?.close()
        return registry.registerHost(hostId, workspace, cwd, turn, scope).also { host = it }
    }

    /** 单独覆盖某个 DSH 会话（例如 WebView 多标签各自属于不同项目）。 */
    fun bindSession(
        sessionId: String,
        workspace: WorkspaceKey,
        cwd: String,
        turn: ExternalTurn,
        scope: CoroutineScope,
    ): WebSessionRegistry.Session = registry.registerSession(sessionId, hostId, workspace, cwd, turn, scope)

    fun sessions(): List<WebSessionRegistry.Session> = registry.snapshot().filter { it.hostId == hostId }

    override fun close() {
        android.util.Log.i("WebPhoneBridge", "close hostId=" + hostId + "\n" + android.util.Log.getStackTraceString(Throwable()))
        host?.close()
        host = null
        endpoint.close()
        WebPhoneTurns.releaseHost(hostId)
    }

    companion object {
        /** 等 task 侧把 TaskRun 装配好（手机连接最多要几秒）；未登记 host 会立即返回 null。 */
        private val SESSION_SUFFIX = Regex("[a-zA-Z0-9_-]{1,128}")
        private const val BIND_WAIT_MS = 40_000L

        /** 不带 turn 的 Web host：由调用方随后 [attachHost]/[bindHost] 登记。 */
        fun open(): WebPhoneBridge = create(null)

        /** Web host 启动时直接登记 host/workspace 和 per-session turn 生产者。 */
        fun open(
            workspace: WorkspaceKey,
            cwd: String,
            producer: WebSessionRegistry.SessionProducer,
            phoneSettings: PhoneControlSettings,
        ): WebPhoneBridge = create(phoneSettings).also { it.attachHost(workspace, cwd, producer) }

        private fun create(phoneSettings: PhoneControlSettings?): WebPhoneBridge {
            val registry = WebSessionRegistry.get()
            val hostId = WebSessionRegistry.newHostId()
            val tasks = java.util.concurrent.ConcurrentHashMap<String, String>()
            val endpoint = LocalPhoneMcp(
                phoneGeneration = phoneSettings?.let { it::generation },
                webTask = tasks::get,
                trackHandoff = WebPhoneTurns::trackHandoff,
                claimPhone = WebPhoneTurns::claimPhone,
                awaitPhone = WebPhoneTurns::awaitPhone,
                leaseState = { WebPhoneTurns.leaseSnapshot() },
                preemptSession = { session -> WebPhoneTurns.preemptWaiting(session) },
                updatePhoneTurnGeneration = { wire, token, generation, acquire ->
                    val accepted = wire.startsWith("$hostId.") && SESSION_SUFFIX.matches(wire.substringAfter('.')) &&
                        WebPhoneTurns.updatePhoneTurn(wire, token, generation, acquire)
                    if (accepted) {
                        if (acquire) tasks[wire] = token else tasks.remove(wire, token)
                    }
                    accepted
                },
                ownsPhone = { wire, token, generation ->
                    wire.startsWith("$hostId.") && SESSION_SUFFIX.matches(wire.substringAfter('.')) &&
                        WebPhoneTurns.ownsPhone(wire, token, generation)
                },
                updateWebTask = { session, task, active ->
                    if (session.startsWith("$hostId.") && SESSION_SUFFIX.matches(session.substringAfter('.'))) {
                        if (active) tasks[session] = task else tasks.remove(session, task)
                    }
                },
                gateTakeover = true,
                unboundTools = if (BuildConfig.HARNESS_PRODUCT) harnessPhoneToolSpecs() else emptyList(),
                awaitBinding = { raw -> withTimeoutOrNull(BIND_WAIT_MS) { registry.obtain(raw) } },
                resolve = registry::resolve,
                onError = { failure -> Log.w("DeckPhoneMcp", "request failed: ${failure.javaClass.simpleName}", failure) },
            )
            return WebPhoneBridge(hostId, registry, endpoint)
        }
    }
}
