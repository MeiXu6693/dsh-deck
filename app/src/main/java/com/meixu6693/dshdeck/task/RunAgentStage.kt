package com.meixu6693.dshdeck.task

import com.meixu6693.dshdeck.core.agent.ExternalAgent
import com.meixu6693.dshdeck.core.run.RunSpec
import com.meixu6693.dshdeck.core.safety.gate.ConfirmationGate
import com.meixu6693.dshdeck.core.safety.gate.ScreenRecoveryRequired
import android.os.Build
import android.util.Log
import android.view.Display
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.cap.web.WebHandover
import com.meixu6693.dshdeck.core.action.OutwardPacing
import com.meixu6693.dshdeck.core.agent.AgentLoop
import com.meixu6693.dshdeck.core.agent.TaskState
import com.meixu6693.dshdeck.core.cap.web.WEB
import com.meixu6693.dshdeck.core.run.InputReceipt
import com.meixu6693.dshdeck.core.run.RunInput
import com.meixu6693.dshdeck.core.run.RunOrigin
import com.meixu6693.dshdeck.core.tool.HandBack
import com.meixu6693.dshdeck.settings.FeatureFlags
import com.meixu6693.dshdeck.takeover.HandoverActivity
import com.meixu6693.dshdeck.takeover.HandoverActivityCounter
import com.meixu6693.dshdeck.takeover.Takeover
import com.meixu6693.dshdeck.takeover.TakeoverPort
import com.meixu6693.dshdeck.takeover.stoppedAt
import com.meixu6693.dshdeck.task.TaskRun.Companion.TAG
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal suspend fun TaskRun.assembleAgent(
    a: RunAssembly,
    ph: RunPhone,
    taskGate: TaskGate,
    spec: RunSpec,
    external: ExternalAgent,
): AgentLoop {
    val record = assembleRecord(a)
    val speed = FeatureFlags.get(service).speedFlags()
    val tools = assembleTools(a, ph, spec, speed)
    val app = service.application as DeckApp
    val agent = AgentLoop(
        model = HarnessModelLabel,
        tools = tools.tools,
        basePrompt = "",
        gate = { waiting ->
            if (ph.acquired) phone?.screen?.let { phoneRuntime.awaitUserPick(it, taskGate, waiting) }
            // A lock cycle invalidates any action prepared against the previous screen.
            if (taskGate.pass({ ph.acquired }, waiting)) throw ScreenRecoveryRequired()
        },
        sink = record.sink,
        trace = record.trace,
        maxSteps = env.evalHooks.maxSteps ?: spec.stepBudget ?: AgentLoop.UNLIMITED_STEPS,
        reviewFinalAnswer = false,
        inputTimeoutMs = TaskService.INPUT_TIMEOUT_MS,
        confirmations = ConfirmationGate(),
        approvals = tools.runApproval,
        autonomous = false,
        deskNote = brief,
        confirmTimeoutMs = TaskService.CONFIRM_TIMEOUT_MS,
        selfPackage = service.packageName,
        flags = speed,
        interaction = service.interaction(conversationId, channelPeer),
        streamReplies = true,
        stages = chipStages.takeIf { Build.VERSION.SDK_INT >= 36 && provenance.origin == RunOrigin.Ui },
        userScreens = app.userScreens.source(conversationId),
        outwardPacing = OutwardPacing.human(),
        externalAgent = external,
    )
    loop = agent
    a.liveFeed = agent.events.subscribe(liveEvents)
    mcpExternalId?.let { a.mcpEvents = app.remoteTasks.attach(it, agent.events) }
    assembleTakeover(a, agent, ph, tools)
    return agent
}

private suspend fun TaskRun.assembleTakeover(a: RunAssembly, agent: AgentLoop, ph: RunPhone, t: RunTools) {
    var webStack by a::webStack
    val side = a.side
    val tools = t.tools
    suspend fun <T> io(fallback: T, call: () -> T): T =
        withContext(Dispatchers.IO) { runCatching(call).getOrDefault(fallback) }
    // 接管期间才订阅主屏的无障碍事件:平时没人订阅,服务不复制事件
    var counter: HandoverActivityCounter? = null
    var counting: Job? = null
    val handover = Takeover(object : TakeoverPort {
        override suspend fun agentTopTask(): Int {
            val id = phone?.let { p -> p.display.current?.let { d -> io(-1) { p.shell.topTaskId(d.displayId) } } } ?: -1
            Log.i("DeckHandoff", "agentTopTask=$id")
            return id
        }
        override suspend fun targetTask(): Int {
            val id = phone?.screen?.target?.value?.taskId ?: -1
            Log.i("DeckHandoff", "targetTask=$id")
            return id
        }
        override fun targetPackage() = phone?.screen?.target?.value?.packageName
        override suspend fun packageOf(taskId: Int) = phone?.let { p -> io(null) { p.shell.packageOfTask(taskId) } }
        override suspend fun displayOf(taskId: Int) = phone?.let { p -> io(-1) { p.shell.displayOfTask(taskId) } } ?: -1
        override suspend fun moveToMain(taskId: Int): Boolean {
            val moved = moveTask(taskId, Display.DEFAULT_DISPLAY)
            val display = phone?.let { p -> io(-1) { p.shell.displayOfTask(taskId) } } ?: -1
            Log.i("DeckHandoff", "moveToMain task=$taskId moved=$moved display=$display")
            return moved
        }
        override suspend fun moveBack(taskId: Int) = moveBackToAgent(taskId)
        override suspend fun restoreTarget() = moveBackTarget(ph, fromMainOnly = true)
        override fun setSound(packageName: String, on: Boolean) {
            val p = phone ?: return
            // 交出去的若是目标 App,按目标所属的那份算;别的按本来那份
            val user = p.screen.target.value?.takeIf { it.packageName == packageName }?.let { phoneRuntime.copyUser(it.userId) }
            if (on) {
                if (!p.audio.release(packageName, user)) Log.w(TAG, "could not restore sound of $packageName for takeover")
            } else {
                p.audio.opened(packageName, user)
            }
        }
        override fun unmute(packageName: String) {
            val p = phone ?: return
            val user = p.screen.target.value?.takeIf { it.packageName == packageName }?.let { phoneRuntime.copyUser(it.userId) }
            if (!p.audio.unmute(packageName, user)) Log.w(TAG, "could not restore sound of $packageName from pip takeover")
        }
        override fun muteAgain(packageName: String) {
            val p = phone ?: return
            val user = p.screen.target.value?.takeIf { it.packageName == packageName }?.let { phoneRuntime.copyUser(it.userId) }
            if (!p.audio.muteAgain(packageName, user)) Log.w(TAG, "could not mute again $packageName from pip takeover")
        }
        override fun watchInput(packageName: String) {
            counting?.cancel()
            val c = HandoverActivityCounter(packageName).also { counter = it }
            // 立即订阅:接着发生的第一下操作不能漏
            val a11y = phone?.a11y ?: return
            counting = side.launch(start = CoroutineStart.UNDISPATCHED) {
                a11y.eventsFor(Display.DEFAULT_DISPLAY).collect { e ->
                    c.onEvent(Display.DEFAULT_DISPLAY, e.packageName, e.eventType, e.className, e.eventTime, e.windowId to e.source?.hashCode())
                }
            }
        }
        override suspend fun handoverActivity(): HandoverActivity? {
            val c = counter ?: return null
            val pm = service.packageManager
            val label = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(c.packageName, 0)).toString() }.getOrNull()
            return HandoverActivity(c.inputCount, stoppedAt(phone?.a11y?.let { phoneRuntime.mainWindowTitle(it, c.packageName) }, label, c.lastActivity))
        }
        override fun stopWatching() {
            counting?.cancel()
            counting = null
            counter = null
        }
        override suspend fun resume(result: HandBack) = inbox.send(RunInput.HandBack(result)) == InputReceipt.Accepted
        override fun cancel() { inbox.cancel() }

        override suspend fun showGuest(): Boolean? {
            val guest = ph.guest ?: return null
            if (tools.surface == WEB || !guest.acquired) return null
            if (!guest.handOver()) return false
            withContext(Dispatchers.Main) {
                val open = if (a.phoneTarget == com.meixu6693.dshdeck.settings.PhoneTarget.TwoYi)
                    service.packageManager.getLaunchIntentForPackage(com.meixu6693.dshdeck.settings.PhoneTarget.TWO_YI_PACKAGE)
                else null
                val launched = open != null && runCatching { service.startActivity(open); true }.getOrDefault(false)
                if (!launched) android.widget.Toast.makeText(service, com.meixu6693.dshdeck.R.string.guest_takeover_hint,
                    android.widget.Toast.LENGTH_LONG).show()
            }
            return true
        }

        override suspend fun returnGuest(): Boolean = ph.guest?.handBack() == true

        // 网页界面:把当前标签(同一个页面)拿到主屏的接管界面;手机界面返回 null,走挪任务
        override suspend fun showWeb(reason: String, key: Int): Boolean? {
            // 没打开过网页就不会在网页界面上
            val w = webStack ?: return null
            if (tools.surface != WEB) return null
            val message = takeoverMessage(runState._state.value)
            return withContext(Dispatchers.Main) {
                w.showForTakeover(reason, message, key, WebHandover.taskActions(service, key, this@assembleTakeover.key)) { takeover?.waitKey }
            }
        }

        override fun webBusy() = WebHandover.loginOpen

        override suspend fun returnWeb(loggedIn: Boolean): HandoverActivity? =
            webStack?.let { w -> withContext(Dispatchers.Main) { w.returnFromTakeover(loggedIn) } }
    }, side, queue = service.takeoverQueue, remind = { service.refreshNotifications(this@assembleTakeover) })
    takeover = handover
    handoverRef = handover

    side.launch {
        agent.state.collect {
            if (it == TaskState.Idle) return@collect
            if (it is TaskState.Running && it.preview != null && (gate?.movedAwayPending == true || gate?.userOnPagePending == true || manualControl.state.value != com.meixu6693.dshdeck.core.run.ManualControl.State.Automatic)) return@collect
            val previous = runState._state.value as? TaskState.Running
            if (it is TaskState.Running && previous != null && previous.preview != it.preview &&
                previous.copy(preview = it.preview) == it) {
                // 文字增量只刷新聊天；通知、接管和设备唤醒不需要每个 token 都重跑。
                synchronized(runState.publishLock) { if (!runState.ended) runState.setState(it) }
                return@collect
            }
            handover.onState(it)
            publish(it)
            env.evalHooks.answerFor(it)?.let { answer -> agent.answerInput(answer) }
            env.evalHooks.decisionFor(it)?.let { approved -> agent.answerConfirmation(approved) }
        }
    }
    // 别的任务的接管进出队时,本任务的接管通知要跟着换(排到最前、或后面多了一个)
    if (parallel) side.launch { service.takeoverQueue.changes.collect { service.refreshNotifications(this@assembleTakeover) } }
    side.launch {
        combine(handover.stage, handover.problem) { stage, _ -> stage }.collect {
            runState.setTakeoverStage(it)
            service.refreshNotifications(this@assembleTakeover)
        }
    }
}
