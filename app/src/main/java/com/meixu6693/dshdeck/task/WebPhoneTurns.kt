package com.meixu6693.dshdeck.task

import android.app.NotificationManager
import android.content.Context
import android.util.Log
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.ui.notify.DeckNotify
import com.meixu6693.dshdeck.core.agent.ExternalTurn
import com.meixu6693.dshdeck.core.agent.FailKind
import com.meixu6693.dshdeck.core.agent.TaskState
import com.meixu6693.dshdeck.core.run.Attendance
import com.meixu6693.dshdeck.core.run.ManualControl
import com.meixu6693.dshdeck.core.run.RunOrigin
import com.meixu6693.dshdeck.core.run.RunProvenance
import com.meixu6693.dshdeck.core.cap.phone.grant.PhoneControl
import com.meixu6693.dshdeck.harness.WebSessionRegistry
import com.meixu6693.dshdeck.takeover.Takeover
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.json.JSONObject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** An Android TaskRun supplies the phone tools for one DSH host and session. */
internal object WebPhoneTurns {
    private const val TAG = "DeckWebPhone"

    /** TaskRun 装配（接手机、装工具）最多等这么久；超时按不可用处理。 */
    private const val TURN_WAIT_MS = 30_000L

    internal const val CONVERSATION_PREFIX = "web-phone:"

    private class Pending(val place: WebSessionRegistry.Place) {
        val id = UUID.randomUUID().toString()
        val turn = CompletableDeferred<ExternalTurn?>()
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

    private val control = PhoneControl(
        alive = { wire -> pending[wire]?.run?.job?.isActive == true || sdkAlive(wire) },
    )

    // Web TaskRuns can outlive a prompt. The phone lease ends with the actual turn.
    private val activeWire = MutableStateFlow<String?>(null)
    internal val previewOwner = activeWire.asStateFlow()
    // A main-screen handoff has no preview bitmap. Observe the same state as the DSH card.
    private val handoffWaiting = MutableStateFlow<PhoneControl.Handoff?>(null)
    internal val awaitingHandoff = handoffWaiting.asStateFlow()
    private val takeoverRequests = MutableStateFlow<List<String>>(emptyList())
    internal val takeoverChanges = takeoverRequests.asStateFlow()

    init {
        control.onChange { snapshot ->
            activeWire.value = snapshot.lease.owner.takeIf { snapshot.lease.turn != null }
            handoffWaiting.value = snapshot.handoff?.takeIf { it.phase == PhoneControl.HandoffPhase.Waiting }
            takeoverRequests.value = snapshot.waiting.mapNotNull(control::takeoverId)
        }
    }

    /** Watchers share the lifetime of this exact turn, including on cancellation. */
    internal suspend fun serve(wire: String, run: TaskRun, turn: ExternalTurn): TaskState {
        val entry = pending[wire]?.takeIf { it.run === run } ?: return TaskState.Cancelled
        if (!entry.turn.complete(turn)) return TaskState.Cancelled
        try {
            coroutineScope {
                launch {
                    run.manualControl.state.collect { state ->
                        control.setRunGate(wire, when (state) {
                            ManualControl.State.Requesting -> PhoneControl.RunGate.Requesting
                            ManualControl.State.Manual -> PhoneControl.RunGate.Manual
                            else -> PhoneControl.RunGate.Automatic
                        })
                    }
                }
                run.takeover?.let { takeover ->
                    launch {
                        combine(takeover.stage, takeover.problem) { stage, problem -> stage to problem }
                            .collect { (stage, problem) -> reportHandoff(wire, takeover, stage, problem) }
                    }
                }
                awaitCancellation()
            }
        } finally {
            control.clearHandoffFor(wire)
            control.clearRunGate(wire)
        }
    }

    /** Takeover 的舞台映射到 handoff 生命周期：等待 → 已交还 → 失败（保持已交还，可重试）。 */
    private fun reportHandoff(wire: String, takeover: Takeover, stage: Takeover.Stage, problem: Takeover.Problem?) {
        val key = "$wire.${takeover.waitKey}"
        when (stage) {
            Takeover.Stage.Waiting -> control.openHandoff(key, wire, handoffCalls[wire].orEmpty())
            Takeover.Stage.HandedOver -> {
                control.confirmHandoff(key)
                when (problem) {
                    Takeover.Problem.MoveToMainFailed -> control.failHandoff(key, PhoneControl.HandoffProblem.MoveToMainFailed)
                    Takeover.Problem.MoveBackFailed -> control.failHandoff(key, PhoneControl.HandoffProblem.MoveBackFailed)
                    Takeover.Problem.WebBusy -> control.failHandoff(key, PhoneControl.HandoffProblem.WebBusy)
                    null -> Unit
                }
            }
            else -> control.clearHandoffFor(wire)
        }
    }

    internal fun updatePhoneTurn(wire: String, token: String, generation: Long, acquire: Boolean): Boolean =
        control.turn(wire, token, generation, acquire)

    internal fun ownsPhone(wire: String, token: String, generation: Long): Boolean =
        control.owns(wire, token, generation)

    internal fun releaseHost(hostId: String) = control.releaseHost("$hostId.")

    internal fun claimPhone(wire: String): AutoCloseable? = control.claim(wire)

    /** 会话结束了：立刻放掉手机并唤醒下一个等待者，不用等它再发一次请求。 */
    internal fun settle(wire: String): Boolean = control.settle(wire)

    internal fun takeoverId(wire: String): String? = control.takeoverId(wire)

    suspend fun awaitPhone(wire: String): AutoCloseable? {
        val app = appContext ?: return control.await(wire) {}
        return try {
            control.await(wire) { promptTakeover(app, wire) }
        } finally {
            val next = control.waiting().firstOrNull()
            if (next == null) dismissTakeover(app) else promptTakeover(app, next)
        }
    }

    fun grantTakeover(wire: String, requestId: String): Boolean = control.preempt(wire, requestId)

    private fun promptTakeover(app: Context, wire: String) {
        runCatching {
            val manager = app.getSystemService(NotificationManager::class.java) ?: return
            val requestId = takeoverId(wire) ?: return dismissTakeover(app)
            val action = DeckNotify.action(
                app, TaskService::class.java, TaskService.ACTION_PHONE_TAKEOVER, R.string.phone_takeover,
                android.net.Uri.parse("deck-phone://takeover/$requestId"), wire.hashCode(), approve = true,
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

    /** The overlay must refer to the same waiting call as the DSH conversation card. */
    internal fun handoffRun(request: PhoneControl.Handoff): TaskRun? {
        if (request != awaitingHandoff.value || handoffCalls[request.session] != request.callId) return null
        val run = pending[request.session]?.run ?: return null
        val takeover = run.takeover ?: return null
        return run.takeIf { it.job?.isActive == true && takeover.stage.value == Takeover.Stage.Waiting &&
            request.key == "${request.session}.${takeover.waitKey}" }
    }

    /** Project the existing phone wait onto its DSH page. No prompt text or phone credentials. */
    internal fun watchHandoff(
        scope: CoroutineScope,
        belongsToPage: (wire: String, callId: String) -> Boolean,
        send: (String) -> Unit,
    ): Job = scope.launch {
        awaitingHandoff.map { request ->
            val run = request?.takeIf { belongsToPage(it.session, it.callId) }?.let(::handoffRun)
            val value = if (request == null || run == null) JSONObject.NULL else JSONObject()
                .put("sessionId", request.session.substringAfter('.'))
                .put("callId", request.callId)
                .put("main", run.controllingMainScreen)
            JSONObject().put("phoneHandoff", value).toString()
        }.distinctUntilChanged().collect { data ->
            // A detached document can no longer accept replies. The next page gets the current wait.
            if (runCatching { send(data) }.isFailure) return@launch
        }
    }

    fun trackHandoff(wire: String, callId: String): AutoCloseable? {
        if (handoffCalls.putIfAbsent(wire, callId) != null) return null
        return AutoCloseable { handoffCalls.remove(wire, callId) }
    }

    /**
     * 会话卡片与通知里的「我来操作」：忽略过期卡片（包括同一会话里更早的 call），
     * 并和预览弹窗里的同名按钮共用
     * `PhonePreviewPopup.openOrHandToMain`，把副屏预览移到主屏并留下「完成」悬浮窗；
     * 点击「完成」才会把 App 挪回副屏并交还控制权。只有移不到主屏时才回退到副屏面板内接管。
     */
    suspend fun openHandoff(app: Context, wire: String, callId: String, mainDone: Boolean = false): Int? {
        val request = awaitingHandoff.value?.takeIf { it.session == wire && it.callId == callId }
            ?: return R.string.phone_handoff_unavailable
        val run = handoffRun(request) ?: return R.string.phone_handoff_not_waiting
        val takeover = run.takeover ?: return R.string.phone_handoff_finished
        val key = takeover.waitKey
        if (request.key != "$wire.$key") return R.string.phone_handoff_not_waiting
        // A main-screen task is already visible. Only an explicit completion can resume it.
        if (mainDone != run.controllingMainScreen) return R.string.phone_handoff_unavailable
        if (mainDone) {
            val ok = if (run.manualControl.state.value == ManualControl.State.Manual) run.finishScreenControl(key)
                else takeover.handBack(key)
            return if (ok) null else R.string.phone_handoff_not_waiting
        }
        if (com.meixu6693.dshdeck.webshell.PhonePreviewPopup.handlingOnMain(run)) return R.string.deck_handoff_finish
        return if (com.meixu6693.dshdeck.webshell.PhonePreviewPopup.openOrHandToMain(app, run, key)) null
        else R.string.screen_control_failed
    }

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
        val entry = Pending(place)
        if (pending.putIfAbsent(wire, entry) != null) return null
        var attached = false
        try {
            if (!TaskService.startWebPhone(app, wire, entry.id)) return null
            val turn = withTimeoutOrNull(TURN_WAIT_MS) { entry.turn.await() } ?: return null
            attached = true
            return WebSessionRegistry.Produced(turn) { release(wire, entry) }
        } finally {
            if (!attached) release(wire, entry)
        }
    }

    private fun release(wire: String, entry: Pending) {
        if (!pending.remove(wire, entry)) return
        entry.turn.complete(null)
        control.settle(wire)
        entry.run?.cancel()
    }

    /** A delayed service intent cannot create or cancel a replacement run. */
    internal fun start(service: TaskService, wire: String, requestId: String) {
        val entry = pending[wire]
        if (entry == null || entry.id != requestId || entry.run != null) {
            service.endWebPhoneRun()
            return
        }
        val run = TaskRun(
            conversationId = CONVERSATION_PREFIX + wire,
            goal = "DSH web session",
            service = service,
            scope = service.scope,
        )
        run.webPhoneWire = wire
        run.webPhoneWorkspace = entry.place.workspace
        run.provenance = RunProvenance(RunOrigin.HarnessSchedule, Attendance.Reachable)
        entry.run = run
        service.rememberWebPhoneRun(wire, run)
        val job = service.scope.launch(start = CoroutineStart.LAZY) {
            if (pending[wire] !== entry) return@launch
            val end = try {
                run.execute(emptyList())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Log.w(TAG, "web phone run failed: ${failure.javaClass.simpleName}")
                TaskState.Failed(failure.message ?: failure::class.java.simpleName, FailKind.Environment)
            }
            run.end(end)
        }
        run.job = job
        job.invokeOnCompletion {
            service.forgetWebPhoneRun(wire, run)
            if (pending.remove(wire, entry)) {
                entry.turn.complete(null)
                control.settle(wire)
            }
            service.endWebPhoneRun()
        }
        job.start()
    }
}
