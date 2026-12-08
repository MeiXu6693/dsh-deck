package com.meixu6693.dshdeck.task

import android.content.Context
import android.util.Log
import com.meixu6693.dshdeck.cap.sandbox.WorkspaceKey
import com.meixu6693.dshdeck.core.agent.ExternalTurn
import com.meixu6693.dshdeck.core.agent.FailKind
import com.meixu6693.dshdeck.core.agent.TaskState
import com.meixu6693.dshdeck.core.run.Attendance
import com.meixu6693.dshdeck.core.run.ManualControl
import com.meixu6693.dshdeck.core.run.RunOrigin
import com.meixu6693.dshdeck.core.run.RunProvenance
import com.meixu6693.dshdeck.harness.WebPhoneAgent
import com.meixu6693.dshdeck.harness.WebSessionRegistry
import com.meixu6693.dshdeck.takeover.Takeover
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * DSH Web 会话的 Android turn 生产者。
 *
 * Web host 启动时 [WebSessionRegistry] 登记 host/workspace（见 HarnessHost），并装上这里给的
 * [WebSessionRegistry.SessionProducer]；某个 DSH 会话第一次调用 phone 工具时，registry 的 obtain()
 * 调到这里：让 TaskService 起一个只服务该会话的 TaskRun（一个 DSH 会话一个，复用同一个），
 * RunAssembly 照常装配手机工具，[WebPhoneAgent] 接住 runExternal 产出的 [ExternalTurn] 并挂起。
 *
 * 等不到 turn（没起服务、装配失败、超时、host 已关）就返回 null，registry 回
 * `phone_unavailable_for_session`，绝不静默换成别的 turn。
 */
internal object WebPhoneTurns {
    private const val TAG = "DeckWebPhone"

    /** TaskRun 装配（接手机、装工具）最多等这么久；超时按不可用处理。 */
    private const val TURN_WAIT_MS = 30_000L

    internal const val CONVERSATION_PREFIX = "web-phone:"

    private class Pending {
        val turn = CompletableDeferred<ExternalTurn?>()
        @Volatile var cancel: (() -> Unit)? = null
        @Volatile var run: TaskRun? = null
    }

    private val pending = ConcurrentHashMap<String, Pending>()
    private val handoffCalls = ConcurrentHashMap<String, String>()
    private val phoneUseLock = Any()
    private var phoneOwner: String? = null
    private var phoneOwnerSince = 0L
    private var phoneCalls = 0
    private var phoneTurn: String? = null

    /** 单次持有上限：到点后别的会话可以直接接手，避免一个卡死的会话把手机永久占住。 */
    private const val MAX_HOLD_MS = 5 * 60_000L
    /** 测试可替换的时钟。 */
    internal var clock: () -> Long = System::currentTimeMillis

    internal fun updatePhoneTurn(wire: String, token: String, acquire: Boolean): Boolean = synchronized(phoneUseLock) {
        if (acquire) {
            val claim = claimPhone(wire) ?: return false
            phoneTurn = token
            claim.close()
        } else if (phoneOwner == wire && phoneTurn == token) {
            phoneTurn = null
            if (phoneCalls == 0) phoneOwner = null
        }
        true
    }

    internal fun releaseHost(hostId: String) = synchronized(phoneUseLock) {
        if (phoneOwner?.startsWith("$hostId.") == true) {
            phoneTurn = null
            if (phoneCalls == 0) phoneOwner = null
        }
    }

    internal fun claimPhone(wire: String): AutoCloseable? = synchronized(phoneUseLock) {
        var owner = phoneOwner
        if (owner != null && owner != wire) {
            if (clock() - phoneOwnerSince <= MAX_HOLD_MS) return null
            // 超时占用：强制收回，别让卡死的会话一直占着手机。
            phoneOwner = null
            phoneCalls = 0
            phoneTurn = null
            owner = null
        }
        val otherManualControl = pending.any { (session, entry) ->
            if (session == wire) return@any false
            val state = entry.run?.manualControl?.state?.value
            state == ManualControl.State.Requesting || state == ManualControl.State.Manual
        }
        if (otherManualControl) return null
        phoneOwner = wire
        if (owner == null) phoneOwnerSince = clock()
        phoneCalls++
        AutoCloseable {
            synchronized(phoneUseLock) {
                if (phoneOwner != wire) return@synchronized
                if (--phoneCalls <= 0 && phoneTurn == null) {
                    phoneCalls = 0
                    phoneOwner = null
                }
            }
        }
    }

    internal class Handoff(val run: TaskRun, val waitKey: Int)

    fun trackHandoff(wire: String, callId: String): AutoCloseable? {
        if (handoffCalls.putIfAbsent(wire, callId) != null) return null
        return AutoCloseable { handoffCalls.remove(wire, callId) }
    }

    fun handoff(hostId: String, sessionId: String, callId: String): Handoff? {
        val wire = "$hostId.$sessionId"
        if (handoffCalls[wire] != callId) return null
        val run = pending[wire]?.run?.takeIf { it.job?.isActive == true } ?: return null
        val takeover = run.takeover?.takeIf { it.stage.value == Takeover.Stage.Waiting } ?: return null
        return Handoff(run, takeover.waitKey)
    }

    /**
     * Web 卡片点「我来操作」：按 DSH 会话 + 调用 ID 找到仍在等待的接管，
     * 把目标应用拉到主屏交给用户。返回 false 表示该调用已结束或已不等待。
     */
    fun openHandoff(app: Context, sessionId: String, callId: String): Boolean {
        val wire = handoffCalls.entries
            .firstOrNull { it.key.substringAfter('.') == sessionId && it.value == callId }
            ?.key ?: return false
        val run = pending[wire]?.run?.takeIf { it.job?.isActive == true } ?: return false
        val takeover = run.takeover?.takeIf { it.stage.value == Takeover.Stage.Waiting } ?: return false
        val key = takeover.waitKey
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch {
            takeover.handOver(key)
        }
        return true
    }

    /** 已经放弃/关闭的 wire：迟到的 TaskRun 看到它就直接按取消收尾，不再装配。 */
    private val abandoned = ConcurrentHashMap.newKeySet<String>()

    /** HarnessHost 启动 Web profile 时安装的生产者；每个 DSH 会话首次调用 phone 工具时产出 turn。 */
    fun producer(context: Context): WebSessionRegistry.SessionProducer {
        val app = context.applicationContext
        return WebSessionRegistry.SessionProducer { hostId, sessionId, place ->
            open(app, hostId, sessionId, place)
        }
    }

    private suspend fun open(
        app: Context,
        hostId: String,
        sessionId: String,
        place: WebSessionRegistry.Place,
    ): WebSessionRegistry.Produced? {
        val wire = "$hostId.$sessionId"
        val entry = pending[wire] ?: run {
            val fresh = Pending()
            val prior = pending.putIfAbsent(wire, fresh)
            if (prior != null) {
                prior
            } else {
                abandoned.remove(wire)
                TaskService.startWebPhone(app, wire, place.workspace.wire, place.cwd)
                fresh
            }
        }
        val turn = withTimeoutOrNull(TURN_WAIT_MS) { entry.turn.await() }
        if (turn == null) {
            abandon(app, wire)
            Log.w(TAG, "no Android turn for web session $wire")
            return null
        }
        return WebSessionRegistry.Produced(turn) { release(app, wire) }
    }

    /** TaskRun 里的 [WebPhoneAgent] 接住本轮 turn；false = 会话已超时/关闭，run 立即按取消收尾。 */
    internal fun attach(wire: String, run: TaskRun, turn: ExternalTurn): Boolean {
        val entry = pending[wire] ?: return false
        entry.cancel = { run.service.scope.launch { run.cancel() } }
        entry.run = run
        return entry.turn.complete(turn)
    }

    /** 生产者还没接上 turn 前 host 就关了/超时了：TaskRun 不再装配。 */
    internal fun consumeAbandoned(wire: String): Boolean = abandoned.remove(wire)

    /** TaskRun 收尾：这个会话不再有可用 turn，下一次首调重新起一个。 */
    internal fun finished(wire: String) {
        pending.remove(wire)
        abandoned += wire
    }

    private fun abandon(app: Context, wire: String) {
        val entry = pending.remove(wire) ?: return
        entry.cancel?.invoke()
        abandoned += wire
        TaskService.cancelWebPhone(app, wire)
    }

    private fun release(app: Context, wire: String) {
        val entry = pending.remove(wire) ?: return
        entry.cancel?.invoke()
        abandoned += wire
        TaskService.cancelWebPhone(app, wire)
    }
}

/** 起一个只服务 DSH Web 会话 [wire] 的 run；该会话的 phone 工具都在它的 RunAssembly 里执行。 */
internal fun TaskService.launchWebPhone(wire: String, workspaceWire: String, cwd: String) {
    val run = TaskRun(
        conversationId = WebPhoneTurns.CONVERSATION_PREFIX + wire,
        goal = "DSH web session $wire ($cwd)",
        service = this,
        scope = scope,
    )
    run.webPhoneWire = wire
    run.webPhoneWorkspace = WorkspaceKey.parse(workspaceWire)
    run.provenance = RunProvenance(RunOrigin.HarnessSchedule, Attendance.Reachable)
    rememberWebPhoneRun(wire, run)
    run.job = scope.launch {
        try {
            val end = try {
                run.execute(emptyList())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.w(WEB_PHONE_TAG, "web phone run $wire failed", failure)
                TaskState.Failed(failure.message ?: failure::class.java.simpleName, FailKind.Environment)
            }
            run.end(end)
        } finally {
            forgetWebPhoneRun(wire, run)
            darkScreen.onRunEnded(run)
            WebPhoneTurns.finished(wire)
            endWebPhoneRun()
        }
    }
}

private const val WEB_PHONE_TAG = "DeckWebPhone"
