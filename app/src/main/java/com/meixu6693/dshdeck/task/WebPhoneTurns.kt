package com.meixu6693.dshdeck.task

import android.app.NotificationManager
import android.content.Context
import android.util.Log
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.ui.notify.DeckNotify
import com.meixu6693.dshdeck.cap.sandbox.WorkspaceKey
import com.meixu6693.dshdeck.core.agent.ExternalTurn
import com.meixu6693.dshdeck.core.agent.FailKind
import com.meixu6693.dshdeck.core.agent.TaskState
import com.meixu6693.dshdeck.core.run.Attendance
import com.meixu6693.dshdeck.core.run.ManualControl
import com.meixu6693.dshdeck.core.run.RunOrigin
import com.meixu6693.dshdeck.core.run.RunProvenance
import com.meixu6693.dshdeck.core.cap.phone.grant.PhoneControl
import com.meixu6693.dshdeck.harness.WebPhoneAgent
import com.meixu6693.dshdeck.harness.WebSessionRegistry
import com.meixu6693.dshdeck.takeover.Takeover
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.coroutines.flow.combine
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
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
    /** 抢占提示的通知编号（同一时刻只有一条）。 */
    private const val TAKEOVER_NOTICE = 4211
    /** 发抢占提示要用；producer 装配时记下来。 */
    private var appContext: Context? = null

    /** SDK harness 会话的存活判定由 harness 侧登记；Web 会话仍按 run 是否活着算。 */
    @Volatile private var sdkAlive: (String) -> Boolean = { false }

    internal fun watchSdkAlive(check: (String) -> Boolean) {
        sdkAlive = check
    }

    /** 手机归属：同一时刻只归一个会话；换手只有「释放」和「强行接管」两条路。 */
    private val ownership = com.meixu6693.dshdeck.core.cap.phone.grant.PhoneOwnership(
        alive = { wire -> pending[wire]?.run?.job?.isActive == true || sdkAlive(wire) },
    )

    /** 单一真相源：租约 + runGate + handoff 都汇报到这里（docs/design/specs/2026-12-09-phone-control.md）。 */
    internal val control get() = ownership.control

    /** TaskRun 的状态流接到控制机上；run 结束由 collect 自动取消。 */
    internal fun watchRun(wire: String, run: TaskRun) {
        run.service.scope.launch {
            run.manualControl?.state?.collect { state ->
                control.setRunGate(wire, when (state) {
                    ManualControl.State.Requesting -> PhoneControl.RunGate.Requesting
                    ManualControl.State.Manual -> PhoneControl.RunGate.Manual
                    else -> PhoneControl.RunGate.Automatic
                })
            }
        }
        run.takeover?.let { takeover ->
            run.service.scope.launch {
                combine(takeover.stage, takeover.problem) { stage, problem -> stage to problem }
                    .collect { (stage, problem) -> reportHandoff(wire, takeover, stage, problem) }
            }
        }
        run.job?.invokeOnCompletion {
            control.clearHandoffFor(wire.substringAfter('.'))
            control.clearRunGate(wire)
        }
    }

    /** Takeover 的舞台映射到 handoff 生命周期：等待 → 已交还 → 失败（保持已交还，可重试）。 */
    private fun reportHandoff(wire: String, takeover: Takeover, stage: Takeover.Stage, problem: Takeover.Problem?) {
        val session = wire.substringAfter('.')
        val key = takeover.waitKey.toString()
        when (stage) {
            Takeover.Stage.Waiting -> control.openHandoff(key, session, callId = "")
            Takeover.Stage.HandedOver -> {
                control.confirmHandoff(key)
                when (problem) {
                    Takeover.Problem.MoveToMainFailed -> control.failHandoff(key, PhoneControl.HandoffProblem.MoveToMainFailed)
                    Takeover.Problem.MoveBackFailed -> control.failHandoff(key, PhoneControl.HandoffProblem.MoveBackFailed)
                    Takeover.Problem.WebBusy -> control.failHandoff(key, PhoneControl.HandoffProblem.WebBusy)
                    null -> Unit
                }
            }
            else -> control.clearHandoffFor(session)
        }
    }

    internal fun updatePhoneTurn(wire: String, token: String, acquire: Boolean): Boolean =
        ownership.turn(wire, token, acquire)

    internal fun updatePhoneTurn(wire: String, token: String, generation: Long, acquire: Boolean): Boolean =
        ownership.turn(wire, token, generation, acquire)

    internal fun ownsPhone(wire: String, token: String, generation: Long): Boolean =
        ownership.owns(wire, token, generation)

    internal fun releaseHost(hostId: String) = ownership.releaseHost("$hostId.")

    internal fun claimPhone(wire: String): AutoCloseable? = ownership.claim(wire)

    /** 会话结束了：立刻放掉手机并唤醒下一个等待者，不用等它再发一次请求。 */
    internal fun settle(wire: String): Boolean = ownership.settle(wire)

    /** 用户在会话里点了「强行接管」：占用者下一次手机操作转成等待。 */
    internal fun preempt(wire: String): Boolean = ownership.preempt(wire)

    /** 租约快照，给插件渲染请求框和排查日志用。 */
    internal fun leaseState() = ownership.state()

    /** deck/leaseState 的线上格式：owner/waiting 里的 session 用 DSH 会话 id（去掉 host 前缀）。 */
    internal fun leaseSnapshot(): JsonObject {
        val snap = control.snapshot()
        return buildJsonObject {
            put("ok", true)
            snap.lease.owner?.let { put("owner", it.substringAfter('.')); put("ownerWire", it) }
            put("paused", snap.paused)
            putJsonArray("waiting") {
                snap.waiting.forEach { wire ->
                    add(buildJsonObject { put("wire", wire); put("session", wire.substringAfter('.')) })
                }
            }
            put("runGate", snap.runGate.name.lowercase())
            put("automatic", snap.automatic)
            snap.handoff?.let { handoff ->
                putJsonObject("handoff") {
                    put("key", handoff.key)
                    put("session", handoff.session.substringAfter('.'))
                    put("callId", handoff.callId)
                    put("phase", handoff.phase.name.lowercase())
                    put("since", handoff.since)
                    handoff.problem?.let { put("problem", it.name.replace(Regex("([A-Z])"), "-$1").lowercase().removePrefix("-")) }
                }
            }
            // 兼容旧插件字段：manual/takeover 由新字段派生。
            put("manual", snap.runGate.name.lowercase())
            put("takeover", snap.handoff?.phase?.name?.lowercase() ?: "none")
        }
    }

    /** 会话内请求框点了「强行接管」：按 DSH 会话 id 找等待中的那条 wire。 */
    internal fun preemptWaiting(session: String): Boolean {
        val wire = ownership.waiting().firstOrNull { it == session || it.substringAfter('.') == session } ?: return false
        return ownership.preempt(wire)
    }

    /**
     * 拿手机；被别的会话占着就一直等，没有超时。
     * 等的时候发一条抢占提示，用户点「强行接管」立刻换手，点别处就继续等占用者释放。
     */
    suspend fun awaitPhone(wire: String): AutoCloseable? {
        // SDK harness 一路没有通知上下文，也要照常挂起；会话内的请求框由插件渲染。
        val app = appContext ?: return ownership.await(wire) {}
        return ownership.await(wire) {
            // 每一轮等待都确保提示还在：上一轮被别的等待者抢到后，通知会被它撤掉。
            Log.i(TAG, "phone busy: session \$wire waits for takeover (owner=\${ownership.owner()})")
            promptTakeover(app, wire)
        }?.also { dismissTakeover(app) }
    }

    /** Web 卡片点了「强行接管」：它只知道 DSH 会话 id，按后缀找等待中的那条。 */
    fun takeoverForSession(sessionId: String): Boolean {
        val wire = ownership.waiting().firstOrNull { it.substringAfter('.') == sessionId } ?: return false
        grantTakeover(wire)
        return true
    }

    /** 用户点了「强行接管」：把占用者踢下台，放行这个会话。 */
    fun grantTakeover(wire: String) {
        Log.i(TAG, "phone takeover granted to \$wire (owner was \${ownership.owner()})")
        ownership.grantTakeover(wire)
    }

    private fun promptTakeover(app: Context, wire: String) {
        runCatching {
            val manager = app.getSystemService(NotificationManager::class.java) ?: return
            val action = DeckNotify.action(
                app, TaskService::class.java, TaskService.ACTION_PHONE_TAKEOVER, R.string.phone_takeover,
                android.net.Uri.parse("deck-phone://takeover"), wire.hashCode(),
            ) { it.putExtra(TaskService.EXTRA_PHONE_TAKEOVER_WIRE, wire) }
            val notice = DeckNotify.base(
                app, TaskService.CHANNEL_ATTENTION,
                app.getString(R.string.phone_in_use_title), app.getString(R.string.phone_in_use_body),
            )
                .setAutoCancel(true)
                .addAction(action)
                .build()
            manager.notify(TAKEOVER_NOTICE, notice)
        }.onFailure { Log.w(TAG, "could not prompt phone takeover", it) }
    }

    private fun dismissTakeover(app: Context) {
        runCatching { app.getSystemService(NotificationManager::class.java)?.cancel(TAKEOVER_NOTICE) }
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
     * Web 卡片点「我来操作」：按 DSH 会话 + 调用 ID 找到仍在等待的接管，走和通知相同的入口
     * （副屏面板优先，接不了才把 App 挪到主屏）。返回 false 表示该调用已结束或已不等待。
     */
    fun openHandoff(app: Context, sessionId: String, callId: String): Boolean =
        openHandoffReason(app, sessionId, callId) == null

    /** 打开接管预览；成功返回 null，失败返回给界面看的原因（不再静默 return false）。 */
    fun openHandoffReason(app: Context, sessionId: String, callId: String): String? {
        // 卡片可能是上一轮留下的：trackHandoff 记录可能已经随回合结束清掉。
        // 这时按会话找回当前那次运行，仍然把控制权交出去，而不是让按钮点了没反应。
        val wire = handoffCalls.entries
            .firstOrNull { it.key.substringAfter('.') == sessionId && it.value == callId }
            ?.key
            ?: pending.keys.firstOrNull { it.substringAfter('.') == sessionId }
            ?: return "no_run"
        val run = pending[wire]?.run?.takeIf { it.job?.isActive == true } ?: return "run_finished"
        val takeover = run.takeover?.takeIf { it.stage.value == Takeover.Stage.Waiting } ?: return "not_waiting"
        val key = takeover.waitKey
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch {
            // 和通知、副屏里的「我来操作」同一条路:能展开副屏面板就展开(带「完成」),
            // 展开不了才退回把 App 挪到主屏;退回前先把小窗收掉,不让它挂在屏幕上。
            if (!com.meixu6693.dshdeck.webshell.PhonePreviewPopup.openOrHandToMain(app, run, key)) {
                android.widget.Toast.makeText(app, R.string.screen_control_failed, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        return null
    }

    /** 已经放弃/关闭的 wire：迟到的 TaskRun 看到它就直接按取消收尾，不再装配。 */
    private val abandoned = ConcurrentHashMap.newKeySet<String>()

    /** HarnessHost 启动 Web profile 时安装的生产者；每个 DSH 会话首次调用 phone 工具时产出 turn。 */
    fun producer(context: Context): WebSessionRegistry.SessionProducer {
        val app = context.applicationContext
        appContext = app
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
                if (!TaskService.startWebPhone(app, wire, place.workspace.wire, place.cwd)) {
                    // 服务起不来（App 已退出、被系统拒绝）：立即按绑定失败收尾，
                    // 不让首个调用白等满 TURN_WAIT_MS。
                    pending.remove(wire, fresh)
                    abandoned += wire
                    return null
                }
                fresh
            }
        }
        val turn = withTimeoutOrNull(TURN_WAIT_MS) { entry.turn.await() }
        if (turn == null) {
            abandon(app, wire, entry)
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
        watchRun(wire, run)
        return entry.turn.complete(turn)
    }

    /** 生产者还没接上 turn 前 host 就关了/超时了：TaskRun 不再装配。 */
    internal fun consumeAbandoned(wire: String): Boolean = abandoned.remove(wire)

    /**
     * TaskRun 收尾：这个会话不再有可用 turn，下一次首调重新起一个。
     * 还没接上 turn 就结束（装配失败/被取消）时立刻唤醒正等的首调，
     * 让它按 phone_unavailable_for_session 快速失败，而不是等到 TURN_WAIT_MS。
     */
    internal fun finished(wire: String) {
        pending.remove(wire)?.turn?.complete(null)
        // 会话结束：立刻放掉手机，唤醒下一个等待者（不用等它再发一次请求）。
        ownership.settle(wire)
        abandoned += wire
    }

    private fun abandon(app: Context, wire: String, entry: Pending) {
        if (!pending.remove(wire, entry)) return
        ownership.settle(wire)
        entry.cancel?.invoke()
        abandoned += wire
        TaskService.cancelWebPhone(app, wire)
    }

    private fun release(app: Context, wire: String) {
        val entry = pending.remove(wire) ?: return
        ownership.settle(wire)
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
            WebPhoneTurns.finished(wire)
            endWebPhoneRun()
        }
    }
}

private const val WEB_PHONE_TAG = "DeckWebPhone"
