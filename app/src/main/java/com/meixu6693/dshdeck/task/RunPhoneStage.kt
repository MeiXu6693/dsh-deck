package com.meixu6693.dshdeck.task

import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.core.harness.PhoneCallAdmission
import com.meixu6693.dshdeck.core.harness.PhoneCapabilities
import com.meixu6693.dshdeck.harness.AndroidUseWindow
import com.meixu6693.dshdeck.harness.PhoneDisplay
import com.meixu6693.dshdeck.harness.PhoneDispatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import com.meixu6693.dshdeck.i18n.tr
import com.meixu6693.dshdeck.core.cap.phone.AppPacePlan
import com.meixu6693.dshdeck.core.device.shell.AccessibilityRepair
import com.meixu6693.dshdeck.core.device.shell.HelperRestart
import com.meixu6693.dshdeck.settings.ui.StatusCopy
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.DeadObjectException
import android.os.IBinder
import android.util.DisplayMetrics
import android.os.RemoteException
import android.util.Log
import com.meixu6693.dshdeck.cap.phone.a11y.AndroidScreen
import com.meixu6693.dshdeck.cap.phone.a11y.AppCopyReader
import com.meixu6693.dshdeck.cap.phone.a11y.BasicScreen
import com.meixu6693.dshdeck.cap.phone.a11y.CalendarBulkWriter
import com.meixu6693.dshdeck.cap.phone.a11y.LazyPhoneScreen
import com.meixu6693.dshdeck.cap.phone.a11y.ScreenAccessibility
import com.meixu6693.dshdeck.cap.phone.a11y.PhoneUnavailable
import com.meixu6693.dshdeck.cap.phone.a11y.launchableApps
import com.meixu6693.dshdeck.cap.phone.guest.GuestConnections
import com.meixu6693.dshdeck.cap.phone.guest.GuestScreenPort
import com.meixu6693.dshdeck.settings.PhoneTarget
import com.meixu6693.dshdeck.task.ConfirmationNotifier
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.core.agent.GateReason
import com.meixu6693.dshdeck.core.agent.TaskState
import com.meixu6693.dshdeck.core.device.access.AppAccessDenied
import com.meixu6693.dshdeck.core.run.RunOrigin
import com.meixu6693.dshdeck.core.safety.gate.TargetAppRestoreFailed
import com.meixu6693.dshdeck.core.screen.uistate.ActionResult
import com.meixu6693.dshdeck.cap.phone.display.AgentDisplay
import com.meixu6693.dshdeck.cap.phone.display.LazyAgentDisplay
import com.meixu6693.dshdeck.settings.FeatureFlags
import com.meixu6693.dshdeck.settings.Prerequisites
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.meixu6693.dshdeck.core.cap.web.WEB
import com.meixu6693.dshdeck.task.TaskRun.Companion.SHELL_WAIT_MS
import com.meixu6693.dshdeck.task.TaskRun.Companion.DISPLAY_RETRY_MS
import com.meixu6693.dshdeck.task.TaskRun.Companion.WAITING_DISPLAY
import com.meixu6693.dshdeck.task.TaskRun.Companion.A11Y_WAIT_MS
import com.meixu6693.dshdeck.task.TaskRun.Companion.NO_PHONE_HELPER
import com.meixu6693.dshdeck.task.TaskRun.Companion.NO_PHONE_HELPER_USB
import com.meixu6693.dshdeck.task.TaskRun.Companion.NO_PHONE_HELPER_SHIZUKU
import com.meixu6693.dshdeck.task.TaskRun.Companion.TAG

// 运行装配:接手机、准备手机端口、锁屏关卡
internal suspend fun TaskRun.assemblePhone(a: RunAssembly): RunPhone {
    var watcher by a::watcher
    var afterTask by a::afterTask
    var accessGuard by a::accessGuard
    var smsPrivacy by a::smsPrivacy
    val appAccess = (service.application as DeckApp).appAccess
    val metrics = phoneRuntime.mainScreenMetrics()
    // 在 App 里操作的节奏(设置 › 任务运行,未覆盖的 App 跟随全局;评测、真机验收按钩子覆盖,
    // 钩子设了档位时按应用覆盖不参与——评测要的是确定)
    val hooked = env.evalHooks.operatingPace
    val pace = AppPacePlan(hooked ?: FeatureFlags.get(service).operatingPace(), if (hooked == null) FeatureFlags.get(service).appPaceOverrides() else emptyMap())
    // 助手是否连着;没接上手机之前当作连着(网页、沙箱的步骤不看它)
    val shellUp = MutableStateFlow(true)
    val states = DeviceStateWatcher(service) { id -> phone?.shell?.topTaskId(id) ?: -1 }.also { watcher = it }
    if (a.phoneTarget != PhoneTarget.Android)
        return assembleGuestPhone(a, appAccess, metrics, pace, states)

    val phoneScreen = LazyPhoneScreen(metrics.widthPixels, metrics.heightPixels,
        listApps = { withContext(Dispatchers.IO) { launchableApps(service.packageManager, service.packageName) } },
        // 另一份用户里的 App 要问内置助手:助手已经连着才问,不为它去接
        appCopies = {
            phoneServices.hub.shell.value?.takeIf { phoneServices.hub.matchesTransport(it, a.transport) }?.let { s ->
                withContext(Dispatchers.IO) { runCatching { AppCopyReader.read(s, launchableApps(service.packageManager, service.packageName)) }.getOrNull() }
            }.orEmpty()
        },
        // shareWorkspaceAudio is always supplied to AndroidScreen above, so this capability check stays lazy.
        canShareAudio = true,
        calendarBulkWriter = { events ->
            withContext(Dispatchers.IO) { CalendarBulkWriter.insert(service, events) }
        },
    ) { connectPhone(a, appAccess, metrics, pace, shellUp, states) }
    if (a.externalAgent != null) a.reconnectPhone = prepare@{ target, reading, opensDisplay, valid ->
        val manager = phoneServices.shellManager
        val dm = service.getSystemService(DisplayManager::class.java)
        val main = useMainScreen()
        if (!valid()) throw PhoneDispatch.Refused("phone_permission_changed")
        if (main && PhoneCapabilities.isBasicControl(phoneServices.interactiveTools(true))) {
            if (phone != null || basicScreen?.connected() == false) discardHarnessPhone(a)
            val screen = basicScreen ?: run {
                val service = ScreenAccessibility.instance.value ?: throw PhoneDispatch.Refused("phone_permission_changed")
                val primary = BasicScreen(service, phoneDisplayGeneration.incrementAndGet())
                phoneScreen.bindBasic(primary)
                basicScreen = primary
                a.phoneSideJob = a.side.launch(Dispatchers.Main.immediate) {
                    com.meixu6693.dshdeck.webshell.PhonePreviewPopup.watchMainControl(this@assemblePhone)
                }
                primary
            }
            if (!valid() || !screen.connected()) throw PhoneDispatch.Refused("phone_permission_changed")
            val meta = withContext(Dispatchers.IO) { screen.metadata() }
            return@prepare PhoneDisplay(phoneDisplayGeneration.get(), true, meta?.takeIf {
                target == null || (it.packageName == target.packageName && it.user == target.user)
            })
        }
        if (basicScreen != null) discardHarnessPhone(a)
        if (phone?.screen?.mainScreen?.let { it != main } == true) discardHarnessPhone(a)
        val old = phone
        val oldDisplay = old?.display?.current
        val oldWorks = old != null && phoneServices.hub.shell.value === old.shell && old.shell.asBinder().isBinderAlive &&
            (oldDisplay == null || dm.getDisplay(oldDisplay.displayId)?.isValid == true)
        var rejected = old?.shell?.takeIf { !oldWorks && oldDisplay != null && phoneServices.hub.shell.value === it }
        if (!oldWorks && old != null) discardHarnessPhone(a)
        repeat(2) {
            if (!valid()) throw PhoneDispatch.Refused("phone_permission_changed")
            val shell = withTimeoutOrNull(HARNESS_RECOVERY_MS) { manager.readyHelper(rejected) }
            if (shell == null) {
                phoneServices.setupPrompt.request(conversationId, runState.runId.value)
                return@prepare PhoneDisplay(phoneDisplayGeneration.get(), false, reason = "not_connected")
            }
            if (!valid()) throw PhoneDispatch.Refused("phone_permission_changed")
            val replaced = phone?.shell !== shell
            val screen = phoneScreen.bindForHarness(replace = replaced)
                ?: return@prepare PhoneDisplay(
                    phoneDisplayGeneration.get(), false,
                    reason = if (phoneServices.hub.shell.value == null) "not_connected" else "backend_not_ready",
                )
            if (phone?.shell !== shell) {
                discardHarnessPhone(a)
                rejected = null
                return@repeat
            }
            try {
                screen.ensureDisplay()
                val accessible = withContext(Dispatchers.IO) {
                    screen.mainScreen == main && dm.getDisplay(screen.displayId)?.isValid == true &&
                        (if (main) screen.displayId == android.view.Display.DEFAULT_DISPLAY else shell.ownsDisplay(screen.displayId))
                }
                check(accessible) { "Selected display is unavailable" }
                manager.recordWorking(shell)
                phoneServices.setupPrompt.clear()
                // Only an explicit CUA launch may open an app. An observation must stay read-only.
                if (reading && target != null && screen.target.value == null &&
                    currentCoroutineContext()[PhoneCallAdmission]?.androidUse != true
                ) {
                    val restored = withContext(PhoneDispatch(target, false, valid, { phoneServices.hub.shell.value === shell }) { true }) {
                        if (target.user == AppCopyReader.myUser) accessGuard?.openApp(target.packageName, cold = false)
                        else accessGuard?.openAppCopy(target.packageName, target.user, cold = false)
                    }
                    if (restored !is ActionResult.Ok) {
                        throw PhoneDispatch.Refused("phone_target_unavailable")
                    }
                }
                if (target != null && !opensDisplay) {
                    val foreground = withContext(Dispatchers.IO) { screen.foregroundTaskPackage() }
                    if (foreground != null && foreground != target.packageName) {
                        // Match BasicScreen: a read cannot see the selected app. Do not
                        // expose the other app or change focus while observing.
                        if (reading && currentCoroutineContext()[PhoneCallAdmission]?.androidUse == true) {
                            return@prepare PhoneDisplay(phoneDisplayGeneration.get(), true, null)
                        }
                        throw PhoneDispatch.Refused("phone_target_changed")
                    }
                }
                val useMetadata = if (target != null) AndroidUseWindow.read(phone?.screen, target, phoneDisplayGeneration.get()) else null
                return@prepare PhoneDisplay(phoneDisplayGeneration.get(), true, useMetadata)
            } catch (e: PhoneDispatch.Refused) {
                throw e
            } catch (_: RemoteException) {
                rejected = shell
                discardHarnessPhone(a)
            } catch (_: IllegalStateException) {
                rejected = shell
                discardHarnessPhone(a)
            }
        }
        phoneServices.setupPrompt.request(conversationId, runState.runId.value)
        PhoneDisplay(
            phoneDisplayGeneration.get(), false,
            reason = if (phoneServices.hub.shell.value == null) "not_connected" else "backend_not_ready",
        )
    }
    val accessedPhone = com.meixu6693.dshdeck.core.screen.uistate.AppAccessScreenPort(
        phoneScreen, appAccess,
        packages = { basicScreen?.let { listOf(it.metadata()?.packageName) } ?: phone?.screen?.accessPackages().orEmpty() },
        protectedUi = { appAccess.sensitiveUi }, ownPackage = service.packageName,
        windowToken = { ScreenAccessibility.windowGeneration() },
    ).also { accessGuard = it }
    val privatePhone = com.meixu6693.dshdeck.core.cap.phone.sms.SmsPrivateScreen(accessedPhone).also { smsPrivacy = it }
    afterTask = phoneScreen.afterTask
    return RunPhone(appAccess, metrics, pace, shellUp, states, phoneScreen, accessedPhone, privatePhone)
}

private suspend fun TaskRun.assembleGuestPhone(
    a: RunAssembly,
    appAccess: com.meixu6693.dshdeck.settings.AppAccessStore,
    metrics: DisplayMetrics,
    pace: AppPacePlan,
    states: DeviceStateWatcher,
): RunPhone {
    val target = a.phoneTarget
    val slot = GuestConnections.get(service).slot(target)
    withContext(Dispatchers.IO) { runCatching { slot.resume() } }
    val backend = a.resources.acquire(Dispatchers.IO, GuestScreenPort::close) {
        GuestScreenPort(slot, java.util.UUID.randomUUID().toString(), { PhoneTarget.current == target },
            metrics.widthPixels, metrics.heightPixels)
    }
    val accessed = com.meixu6693.dshdeck.core.screen.uistate.AppAccessScreenPort(
        backend, appAccess, packages = backend::packages, protectedUi = { appAccess.sensitiveUi }, ownPackage = service.packageName,
    )
    val privatePhone = com.meixu6693.dshdeck.core.cap.phone.sms.SmsPrivateScreen(accessed)
    a.accessGuard = accessed
    a.smsPrivacy = privatePhone
    val available = MutableStateFlow(slot.peer.value != null)
    a.side.launch {
        while (true) {
            val connected = backend.connected()
            available.value = connected
            val frame = if (connected && backend.acquired && a.previewAllowed())
                backend.preview()?.takeIf { a.previewAllowed() }
            else null
            runState._phoneFrames.value = frame
            runState.publishPreview(frame)
            if (!runState._webOpen.value || conversationId.startsWith(WebPhoneTurns.CONVERSATION_PREFIX)) {
                runState._frames.value = frame
            }
            runState._appShown.value = backend.acquired
            delay(if (connected) 950 else 500)
        }
    }
    return RunPhone(appAccess, metrics, pace, available, states, backend, accessed, privatePhone, backend)
}

/** 接上手机:连内置助手、等无障碍、备好(到第一次 launch_app 才建的)虚拟屏;缺一样就报 phone_unavailable。 */
internal suspend fun TaskRun.connectPhone(a: RunAssembly, appAccess: com.meixu6693.dshdeck.settings.AppAccessStore, metrics: DisplayMetrics, pace: AppPacePlan, shellUp: MutableStateFlow<Boolean>, states: DeviceStateWatcher): AndroidScreen {
    var connection by a::connection
    var mute by a::mute
    var shellDeath by a::shellDeath
    var shellBinder by a::shellBinder
    var dispatcher by a::dispatcher
    val resources = a.resources
    val harness = a.externalAgent != null
    val side = if (harness) {
        val job = SupervisorJob(a.side.coroutineContext[Job])
        a.phoneSideJob = job
        CoroutineScope(a.side.coroutineContext + job)
    } else a.side
    // 版本要求只属于手机操作;旧系统仍可聊天、使用网页和沙箱,也不应被引导去配对不支持的助手。
    if (Build.VERSION.SDK_INT < Prerequisites.MIN_SDK) throw PhoneUnavailable(TaskService.TOO_OLD)
    fun unavailable(): Nothing {
        phoneServices.setupPrompt.request(conversationId, runState.runId.value)
        val hint = if (a.externalAgent != null || provenance.origin == RunOrigin.Mcp ||
            phoneServices.shellControl.transport != a.transport
        ) tr(R.string.phone_selected_transport_unavailable) else when (phoneServices.shellControl.restart) {
            HelperRestart.UsbCommand -> NO_PHONE_HELPER_USB
            HelperRestart.Shizuku -> NO_PHONE_HELPER_SHIZUKU
            HelperRestart.Wireless, HelperRestart.None -> NO_PHONE_HELPER
        }
        throw PhoneUnavailable(hint)
    }
    if (phoneServices.shellControl.transport != a.transport) unavailable()
    val conn = connection ?: phoneServices.sharedShell.acquire().also { connection = it }
    val shell = if (harness) phoneServices.hub.shell.value ?: unavailable()
    else withTimeoutOrNull(SHELL_WAIT_MS) {
        conn.shell.filterNotNull().first { phoneServices.hub.matchesTransport(it, a.transport) }
    } ?: unavailable()
    if (phoneServices.shellControl.transport != a.transport) unavailable()
    // 服务卡在「开着却没运行」、正在自动重启时多等一会儿,修好了接着做,放弃了照常报错
    val a11y = AccessibilityRepair.awaitService(ScreenAccessibility.instance, phoneServices.recovery.accessibilityRepair.phase, A11Y_WAIT_MS)
        ?: throw PhoneUnavailable(StatusCopy.accessibilityUnavailable(phoneServices.recovery.accessibility.value.enabled))
    recovery.beginRun(shell, key)
    // 只有用过手机的任务才跟着 shell 的死活:shell 没了,虚拟屏和上面的 App 一起没了
    if (!harness) {
        shellDeath = IBinder.DeathRecipient {
            shellDied = true
            val running = loop
            if (running != null) running.cancel() else job?.cancel()
        }.also { shell.asBinder().linkToDeath(it, 0) }
        shellBinder = shell.asBinder()
        side.launch {
            combine(conn.shell, phoneServices.shellManager.transport) { current, transport ->
                current === shell && transport == a.transport && phoneServices.hub.matchesTransport(shell, a.transport)
            }.collect { sameConnection ->
                shellUp.value = sameConnection
                if (!sameConnection) {
                    val running = loop
                    if (running != null) running.cancel() else job?.cancel()
                }
            }
        }
    }
    val main = harness && useMainScreen()
    val audio = recovery.audioMute(shell, key).also { mute = it }
    val muter = phoneRuntime.appMuter(shell, audio)
    val agentDisplay = LazyAgentDisplay(metrics.widthPixels, metrics.heightPixels, sizeOf = { it.width to it.height }) {
        check(!main) { "A main screen session cannot create a virtual display" }
        suspend fun create() = resources.acquire(Dispatchers.IO, AgentDisplay::release) { AgentDisplay(shell, metrics.widthPixels, metrics.heightPixels, metrics.densityDpi, service.getSystemService(DisplayManager::class.java)) }
        try {
            create()
        } catch (e: Exception) {
            if (e is CancellationException || e !is IllegalStateException && e !is RemoteException) throw e
            if (!parallel || !service.otherRunHasDisplay(this@connectPhone)) throw e
            // 外壳建不出第二块屏:这次运行期间不再并行;本任务排在后面,等别的任务的屏都放掉再建
            service.taskState.markSecondDisplayFailed()
            publish(TaskState.Held(GateReason.queued(WAITING_DISPLAY)))
            while (service.otherRunHasDisplay(this@connectPhone)) delay(DISPLAY_RETRY_MS)
            create()
        }.also { d ->
            if (harness) phoneDisplayGeneration.incrementAndGet()
            activePhoneDisplay = d
            runState._displayId.value = d.displayId
            runState._pipInput.value = PipInputImpl(shell, d, manualControl, webPhoneWire?.substringAfter('.')) { task, toMain ->
                // The visible task can be a login page in a different package.
                // Use the actual task's user, never guess a profile on failure.
                val pkg = runCatching { shell.packageOfTask(task) }.getOrNull()
                val user = runCatching { shell.userOfTask(task) }.getOrDefault(-1)
                if (!pkg.isNullOrBlank() && user >= 0) {
                    if (toMain) muter.release(pkg, phoneRuntime.copyUser(user))
                    else if (runCatching { shell.displayOfTask(task) }.getOrDefault(-1) == d.displayId) {
                        muter.opened(pkg, phoneRuntime.copyUser(user))
                    }
                }
            }
            side.launch {
                combine(d.frames, runState._appShown.flow) { frame, shown -> frame to shown }.collect { (frame, shown) ->
                    val allowed = frame.takeIf { a.previewAllowed() }
                    runState.publishPreview(allowed)
                    if (dispatcher?.surface != WEB || conversationId.startsWith(WebPhoneTurns.CONVERSATION_PREFIX)) {
                        runState._frames.value = allowed
                        runState._phoneFrames.value = allowed.takeIf { shown }
                    }
                }
            }
            side.launch {
                appAccess.state.collect {
                    if (dispatcher?.surface != WEB && !a.previewAllowed()) {
                        runState._frames.value = null
                        runState._phoneFrames.value = null
                        runState.publishPreview(null)
                    }
                }
            }
        }
    }
    // 占用登记里的名字:另一份用户里的那份单独占,和本来那份互不挡;占着的任务还在不在用它,问内置助手
    fun claimKey(pkg: String, user: Int?) = if (user == null) pkg else "$pkg@$user"
    fun stillUsed(pkg: String, user: Int?): () -> Boolean = {
        runCatching { if (user == null) shell.displayOfPackage(pkg) else shell.displayOfPackageInUser(pkg, user) }.getOrDefault(-1) >= 0
    }
    val screen = AndroidScreen(
        a11y, shell, agentDisplay, { recovery.markClipHeld(it) },
        clipLock = service.clipLock, checkOtherTasks = parallel,
        reserve = { pkg -> service.reservePackage(pkg, key, stillUsed(pkg, null)) },
        reserveCopy = { pkg, user -> service.reservePackage(claimKey(pkg, user), key, stillUsed(pkg, user)) },
        appFree = { pkg, user -> service.packageFree(claimKey(pkg, user), key, stillUsed(pkg, user)) },
        // 模型要了等:等的时候界面写「等另一个任务用完某 App」(仍是在干活,不算要你处理),等完放回原来那句
        awaitApp = { pkg, user, timeoutMs, free ->
            phoneRuntime.waitingForApp(ConfirmationNotifier.appLabel(service, pkg)) { service.awaitPackage(claimKey(pkg, user), key, timeoutMs, free) }
        },
        clipSaved = { original, ours -> recovery.saveClip(original, ours) },
        handedOver = { handoverRef?.handedOver == true || (runState._pipInput.value as? com.meixu6693.dshdeck.cap.phone.display.PreviewPhoneInput)?.onMain == true },
        // 打字一段一段出来;限制浏览快慢的 App(设置里像人/覆盖)打得更慢
        typing = { pkg -> pace.of(pkg).typing() },
        // 启动前就静上,开头几秒也没声;启动被拒就还原
        mainScreen = main,
        beforeOpen = { pkg, user -> if (!main) muter.beforeOpen(pkg, user) },
        notOpened = { pkg, user -> if (!main) muter.notOpened(pkg, user) },
        appAccess = appAccess,
        shareAudioFile = { path -> phoneRuntime.shareWorkspaceAudio(path) },
        shareImageFile = { path -> shareWorkspaceImage(path) },
    )
    val side0 = PhoneSide(shell, a11y, screen, agentDisplay, muter)
    phone = side0
    if (main) {
        phoneDisplayGeneration.incrementAndGet()
        side.launch(Dispatchers.Main.immediate) {
            com.meixu6693.dshdeck.webshell.PhonePreviewPopup.watchMainControl(this@connectPhone)
        }
    } else phoneRuntime.watchTarget(side0, states, side)
    return screen
}

private suspend fun TaskRun.discardHarnessPhone(a: RunAssembly) {
    val previous = phone
    if (previous == null && basicScreen == null) return
    a.phoneSideJob?.cancelAndJoin()
    a.phoneSideJob = null
    phoneDisplayGeneration.incrementAndGet()
    basicScreen = null
    phone = null
    activePhoneDisplay = null
    runState._displayId.value = -1
    runState._pipInput.value = null
    runState._appShown.value = false
    runState._frames.value = null
    runState._phoneFrames.value = null
    runState.publishPreview(null)
    withContext(Dispatchers.IO) {
        previous?.display?.current?.release()
        a.mute?.restoreAll()
    }
    a.mute = null
}

internal val TaskRun.mainScreenSelected: Boolean
    get() = webPhoneWire != null && com.meixu6693.dshdeck.harness.PhoneControlSettings.get(service).operationScreen == "main"

private suspend fun TaskRun.useMainScreen(): Boolean {
    if (!mainScreenSelected) return false
    if (currentCoroutineContext()[PhoneCallAdmission]?.androidUse != true) throw PhoneDispatch.Refused("phone_permission_changed")
    return true
}

internal const val HARNESS_RECOVERY_MS = 55_000L

    // 挪回虚拟屏后等窗口出现,Agent 接下来读屏才读得到
    internal suspend fun TaskRun.moveTask(taskId: Int, to: Int): Boolean {
        val p = phone ?: return false
        val moved = withContext(Dispatchers.IO) { runCatching { p.shell.moveTask(taskId, to) }.getOrDefault(false) }
        if (moved && to == p.display.current?.displayId) p.screen.awaitContent()
        return moved
    }
    // 挪回去的 App 原本就在虚拟屏上,屏一定已经建好;没有屏就没有可挪回的
    internal suspend fun TaskRun.moveBackToAgent(taskId: Int): Boolean {
        val id = phone?.display?.current?.displayId ?: return false
        return moveTask(taskId, id)
    }

internal suspend fun TaskRun.moveBackTarget(ph: RunPhone, fromMainOnly: Boolean = false): Boolean {
    val p = phone ?: return false
    val displayId = p.display.current?.displayId ?: return false
    val target = p.screen.target.value ?: return true
    return try {
        withContext(Dispatchers.IO) {
            restoreTargetApp(p.screen._target, p.shell, displayId, fromMainOnly, ::moveBackToAgent) { app ->
                try {
                    if (app.userId >= 0) ph.accessedPhone.openAppCopy(app.packageName, app.userId, cold = false)
                    else ph.accessedPhone.openApp(app.packageName, cold = false)
                } catch (e: AppAccessDenied) {
                    ActionResult.Failed(e.code)
                }
            }
        }
    } catch (_: DeadObjectException) {
        false
    } catch (_: RemoteException) {
        throw TargetAppRestoreFailed(target.packageName, "Couldn't check the current task for ${target.packageName}.")
    }
}

internal suspend fun TaskRun.assembleGate(ph: RunPhone): TaskGate {
    val shellUp = ph.shellUp
    val states = ph.states
    if (ph.guest != null) {
        return TaskGate(MutableStateFlow(false), shellUp, moveBack = { ph.guest.snapshot().captureError == null })
            .also { gate = it }
    }
    val app = service.application as DeckApp
    // 微信只使用当前绑定会话的独立授权；仍保留 Channel 来源及原有确认/接管规则。
    // 界面任务跟着本机开关走(判定每次重查);定时任务远程/本机两个开关任一即可。
    val unlockAuthorized = taskUnlockAuthorization(provenance.origin, channelPeer,
        localUnlockEnabled = { app.deviceAccess.settings.localEnabled }) { peer ->
        app.wechat.store.canUnlock(peer)
    }
    // 本机任务(界面/定时)在本机开关开着时走本机分流;远程来源永远走远程分流
    fun useLocalUnlock() = (provenance.origin == RunOrigin.Ui || provenance.origin == RunOrigin.Trigger) &&
        app.deviceAccess.settings.localEnabled
    var unlockWasLocal = false
    val taskGate = TaskGate(states.locked, shellUp,
        refreshLocked = states::refresh,
        unattendedUnlock = unlockAuthorized?.let { authorized ->
            {
                // 回锁走无障碍的全局动作、守卫走通知;两样都不在就立不住「锁回去」的义务,不去解锁
                if (ScreenAccessibility.instance.value == null) {
                    states.refresh()
                    "accessibility_unavailable"
                } else if (!service.startUnlockGuard()) {
                    states.refresh()
                    "notification_unavailable"
                } else {
                    unlockWasLocal = useLocalUnlock()
                    val result = try {
                        if (unlockWasLocal) app.deviceAccess.access.unlockLocal(authorized)
                        else app.deviceAccess.access.unlock(authorized)
                    } catch (e: CancellationException) {
                        // 取消后系统仍可能完成已注入的输入:换常驻警告,提醒用户检查锁屏
                        service.notifyRelockFailed()
                        throw e
                    } catch (e: Exception) {
                        service.notifyRelockFailed()
                        throw e
                    }
                    // 真的解开了才挂上回锁义务;本来就没锁(用户在用)的,摘掉刚挂的守卫
                    if (result.performedUnlock) service.noteTaskUnlock() else service.clearUnlockGuardIfSafe()
                    states.refresh()
                    Log.i(TAG, "${provenance.origin} unlock finished: ${result.status}")
                    result.status
                }
            }
        },
        // 本地授权(本机存着的授权)的任务解锁失败后不杀:转为等用户手动解锁
        recoverUnlockFailure = { unlockAuthorized != null },
        onRecoveryFailure = { status -> service.notifyUnlockRecoveryNeeded(conversationId, status) },
        unlockFailureMessage = {
            tr(when {
                provenance.origin == RunOrigin.Channel -> R.string.wechat_unlock_failed
                // 界面任务只有本机分流;定时任务按这次实际走的分流给指引
                provenance.origin == RunOrigin.Ui || unlockWasLocal -> R.string.device_local_unlock_failed
                else -> R.string.trigger_unlock_failed
            })
        },
    ) {
        moveBackTarget(ph)
    }
    gate = taskGate
    return taskGate
}
