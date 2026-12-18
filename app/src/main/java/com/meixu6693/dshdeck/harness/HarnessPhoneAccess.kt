package com.meixu6693.dshdeck.harness

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.core.action.ConfirmChoice
import com.meixu6693.dshdeck.cap.phone.a11y.TargetValidationContext
import com.meixu6693.dshdeck.core.cap.phone.grant.GrantDecision
import com.meixu6693.dshdeck.core.cap.phone.grant.PhoneGrantStore
import com.meixu6693.dshdeck.core.cap.phone.grant.PhoneSource
import com.meixu6693.dshdeck.core.cap.phone.grant.PhoneTarget
import com.meixu6693.dshdeck.core.cap.phone.grant.PhoneCapabilityGroup
import com.meixu6693.dshdeck.core.cap.phone.grant.PhoneToolCatalog
import com.meixu6693.dshdeck.core.agent.ExternalTurn
import com.meixu6693.dshdeck.core.harness.AndroidUseMetadata
import com.meixu6693.dshdeck.core.harness.AndroidUseWindowGate
import com.meixu6693.dshdeck.core.harness.PhoneCallAdmission
import com.meixu6693.dshdeck.core.harness.PhoneLaunchRecovery
import com.meixu6693.dshdeck.core.harness.PhoneReadTarget
import com.meixu6693.dshdeck.core.harness.TargetPolicy
import com.meixu6693.dshdeck.core.harness.UserTakeover
import com.meixu6693.dshdeck.core.safety.gate.ConfirmationRequest
import com.meixu6693.dshdeck.core.safety.gate.IrrevAction
import com.meixu6693.dshdeck.core.safety.gate.PhoneApproval
import com.meixu6693.dshdeck.core.tool.ToolExecution
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import kotlin.coroutines.CoroutineContext

internal data class PhoneDisplay(
    val generation: Long,
    val ready: Boolean,
    val metadata: AndroidUseMetadata? = null,
)

/** One authorization boundary for Android phone calls made through either Harness profile. */
internal class HarnessPhoneAccess(
    private val context: Context,
    private val session: String,
    private val turn: ExternalTurn,
    private val schedule: HarnessScheduledAttachment?,
    private val web: Boolean,
    private val android: Boolean,
    private val currentUser: Int,
    private val manualVersion: () -> Long,
    private val automatic: () -> Boolean,
    private val displayGeneration: () -> Long,
    private val checkConnection: suspend () -> Boolean,
    /** 只要 shell 通道（Shizuku / 无线 ADB）：启动应用与系统命令离不开它。 */
    private val shellReady: suspend () -> Boolean = { true },
    private val foreground: suspend () -> String?,
    private val scopeDescription: (PhoneApp) -> String,
    private val prepare: suspend (PhoneApp?, Boolean, Boolean, () -> Boolean) -> PhoneDisplay,
    private val stillConnected: () -> Boolean,
    private val androidUseWindow: suspend (PhoneApp?) -> AndroidUseMetadata? = { null },
) : ExternalTurn by turn {
    private val settings = PhoneControlSettings.get(context)
    private val journal = context.getSharedPreferences(JOURNAL, Context.MODE_PRIVATE)
    private val lock = Mutex()
    private var target: PhoneApp? = null
    private var once: Pair<String, PhoneApp>? = null
    private var localEpoch: Long? = null
    private var denied = false
    private var deniedCommand = false
    /** 本次调用因为要用户授权而返回 phone_permission_required 时，记下是哪一条请求。 */
    private var pendingApproval: com.meixu6693.dshdeck.core.cap.phone.grant.PhoneApprovalQueue.Pending? = null
    private var needsObservation = false
    private var observedGeneration = 0L
    private var uncertain = journal.contains(session)
    private var readAfterUncertain = false
    /** 冷启动后的首次探活已经成功接上手机后，恢复等待回到原来的长度。 */
    private var readyBudgetSpent = false
    private var metaBase: Long? = null
    private var metaEpoch = 0L
    private var lastMeta: AndroidUseMetadata? = null
    /** Device-side action basis for the negotiated target validation protocol. */
    private var targetBasis = TargetPolicy.Basis.NONE
    private var targetManual: Long? = null
    private var targetTakeover: Long? = null
    private var targetMeta: AndroidUseMetadata? = null
    private var pendingTargetAction: TargetPolicy.Action? = null
    private var pendingTargetContext: TargetValidationContext? = null

    /** Drop only the old target basis; pending/unknown execution state is preserved. */
    private fun invalidateTarget() {
        if (targetBasis != TargetPolicy.Basis.UNCERTAIN) targetBasis = TargetPolicy.Basis.NONE
        targetManual = null
        targetTakeover = null
        targetMeta = null
        pendingTargetAction = null
        pendingTargetContext = null
    }

    private fun targetAction(name: String, arguments: JsonObject): TargetPolicy.Action? = when (name) {
        "phone_tap" -> {
            val clicks = (arguments["clicks"] as? JsonPrimitive)?.intOrNull ?: 1
            val hasRef = (arguments["ref"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.isNotBlank() == true
            when {
                clicks == 2 -> TargetPolicy.Action.DOUBLE
                hasRef -> TargetPolicy.Action.ELEMENT
                else -> TargetPolicy.Action.COORDINATE
            }
        }
        "phone_scroll" -> TargetPolicy.Action.SCROLL
        "phone_type_text", "phone_clear_text" -> TargetPolicy.Action.SET_VALUE
        "phone_back" -> TargetPolicy.Action.BACK
        else -> null
    }

    private fun targetObservationUsable(result: ToolExecution): Boolean {
        val content = result.content
        if (content["ok"] != JsonPrimitive(true)) return false
        if (content["readable"] == JsonPrimitive(false) || content["protected"] == JsonPrimitive(true) ||
            content["captureError"] != null
        ) return false
        val app = (content["currentApp"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return !app.isNullOrBlank()
    }

    private suspend fun targetEffect(
        result: ToolExecution, app: PhoneApp?, expected: AndroidUseMetadata?,
    ): TargetPolicy.Effect {
        if (!stillConnected()) return TargetPolicy.Effect.UNKNOWN
        val meta = currentMeta(app)
        if (meta == null || expected == null || !meta.sameTarget(expected, requireWindow = true)) {
            return TargetPolicy.Effect.SCOPE_CHANGED
        }
        if (result.content["atEnd"] == JsonPrimitive(true)) return TargetPolicy.Effect.NO_PROGRESS
        // Only target-associated evidence from the negotiated input path may
        // confirm progress. Generic ActionEffect small_change (loading,
        // countdown, progress bars, unrelated regions) is deliberately ignored.
        return pendingTargetContext?.observedEffect ?: when (result.content["changed"]) {
            JsonPrimitive(false) -> TargetPolicy.Effect.NO_PROGRESS
            else -> TargetPolicy.Effect.UNKNOWN
        }
    }

    private fun normalizeMeta(meta: AndroidUseMetadata?): AndroidUseMetadata? {
        if (meta == null) return null
        if (metaBase != meta.generation) {
            metaBase = meta.generation
            metaEpoch = 0L
            lastMeta = null
        }
        val prev = lastMeta
        val changed = prev == null ||
            prev.packageName != meta.packageName || prev.user != meta.user ||
            prev.displayId != meta.displayId || prev.windowId != meta.windowId ||
            prev.displayWidth != meta.displayWidth || prev.displayHeight != meta.displayHeight ||
            prev.bounds != meta.bounds || prev.displayInstance != meta.displayInstance
        if (!changed) return prev
        if (prev != null) metaEpoch += 1L
        var generation = meta.generation * USE_GENERATION_SCALE + metaEpoch.coerceAtMost(USE_GENERATION_SCALE - 1)
        if (prev != null && generation <= prev.generation) {
            metaEpoch = (prev.generation - meta.generation * USE_GENERATION_SCALE + 1L).coerceAtLeast(0L)
            generation = meta.generation * USE_GENERATION_SCALE + metaEpoch
        }
        return meta.copy(generation = generation).also { lastMeta = it }
    }

    private suspend fun currentMeta(app: PhoneApp?): AndroidUseMetadata? =
        if (app == null) null else normalizeMeta(androidUseWindow(app))

    private fun validateExpected(
        name: String, app: PhoneApp?, expected: AndroidUseMetadata?, current: AndroidUseMetadata?,
    ): String? = AndroidUseWindowGate.expectedError(name, app?.packageName, app?.user, expected, current)

    private fun withMeta(result: ToolExecution, meta: AndroidUseMetadata?): ToolExecution =
        if (meta == null) result else result.with(content = JsonObject(result.content + ("_androidUse" to meta.toJson())))

    private fun withDispatched(result: ToolExecution): ToolExecution =
        if (result.content["ok"] == JsonPrimitive(true)) {
            result.with(content = JsonObject(result.content + ("dispatched" to JsonPrimitive(true))))
        } else result

    private fun cropScreenshot(result: ToolExecution, meta: AndroidUseMetadata): ToolExecution? {
        val bytes = result.images.firstOrNull() ?: return null
        val bounds = meta.bounds
        val source = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull() ?: return null
        try {
            if (source.width != meta.displayWidth || source.height != meta.displayHeight) return null
            val cropped = if (bounds.x == 0 && bounds.y == 0 &&
                source.width == bounds.width && source.height == bounds.height
            ) source else Bitmap.createBitmap(source, bounds.x, bounds.y, bounds.width, bounds.height)
            val out = ByteArrayOutputStream()
            val ok = runCatching { cropped.compress(Bitmap.CompressFormat.PNG, 100, out) }.getOrDefault(false)
            if (cropped !== source) cropped.recycle()
            return if (ok) result.with(images = listOf(out.toByteArray())) else null
        } finally {
            source.recycle()
        }
    }

    private suspend fun finishPhoneResult(
        name: String, app: PhoneApp?, result: ToolExecution, expected: AndroidUseMetadata?,
    ): ToolExecution {
        val admission = currentCoroutineContext()[PhoneCallAdmission]
        if (result.content["ok"] != JsonPrimitive(true)) {
            if (admission?.targetMode == "input") invalidateTarget()
            return result
        }
        val launch = name == "phone_launch_app"
        val observation = name in observations
        if (admission?.androidUse != true) return result
        if (!admission.valid()) {
            if (admission.targetMode != null) invalidateTarget()
            return failure("phone_permission_changed")
        }
        val input = name in inputTools
        if (!launch && !observation && !input) return result
        if (input) {
            var out = withDispatched(result)
            if (admission.targetMode == "input") {
                val action = pendingTargetAction
                val effect = targetEffect(result, app, expected)
                pendingTargetAction = null
                pendingTargetContext = null
                out = out.with(content = JsonObject(out.content + ("targetEffect" to JsonPrimitive(effect.name))))
                targetBasis = if (action == null) TargetPolicy.Basis.NONE else TargetPolicy.after(action, effect)
                targetManual = manualVersion()
                targetTakeover = UserTakeover.generation
                targetMeta = if (targetBasis == TargetPolicy.Basis.AFTER_SCROLL ||
                    targetBasis == TargetPolicy.Basis.AFTER_ELEMENT
                ) currentMeta(app) else null
                if (targetBasis == TargetPolicy.Basis.NONE || targetBasis == TargetPolicy.Basis.UNCERTAIN) {
                    targetMeta = null
                }
            }
            return out
        }
        if (launch) {
            invalidateTarget()
            var out = withDispatched(result)
            val meta = currentMeta(app)
            if (meta != null) out = withMeta(out, meta)
            return out
        }
        val meta = currentMeta(app)
        if (meta == null || expected == null) {
            if (admission.targetMode != null) invalidateTarget()
            return failure("phone_metadata_unavailable")
        }
        AndroidUseWindowGate.observationCompletionError(expected, meta)?.let {
            if (admission.targetMode != null) invalidateTarget()
            return failure(it)
        }
        if (admission.targetMode == "windows") return withMeta(result, meta)
        if (name == "phone_screenshot" || name == "phone_observe") {
            val cropped = cropScreenshot(result, meta) ?: return failure("phone_screenshot_unavailable")
            val content = JsonObject(cropped.content +
                ("width" to JsonPrimitive(meta.bounds.width)) + ("height" to JsonPrimitive(meta.bounds.height)))
            return withMeta(cropped.with(content = content), meta)
        }
        val currentApp = (result.content["currentApp"] as? JsonPrimitive)?.content
        if (currentApp != null && currentApp != meta.packageName) return failure("phone_target_changed")
        if (admission.targetMode == "state") {
            val stateResult = result.with(content = JsonObject(result.content + ("stability" to JsonPrimitive("unverified"))))
            if (targetObservationUsable(stateResult)) {
                targetBasis = TargetPolicy.Basis.FRESH
                targetManual = manualVersion()
                targetTakeover = UserTakeover.generation
                targetMeta = meta
            } else {
                invalidateTarget()
            }
            return withMeta(stateResult, meta)
        }
        return withMeta(result, meta)
    }

    override suspend fun call(name: String, arguments: JsonObject): ToolExecution {
        val started = System.currentTimeMillis()
        val result = callLocked(name, arguments, System.nanoTime())
        val code = (result.content["error"] as? JsonPrimitive)?.content ?: "ok"
        DeckLog.phone(
            "call " + name + " session=" + session + " web=" + web +
                " elapsed=" + (System.currentTimeMillis() - started) + "ms result=" + code,
        )
        return result
    }

    private suspend fun callLocked(name: String, arguments: JsonObject, requestStartedNs: Long): ToolExecution {
        val epoch = settings.generation() ?: return failure("phone_plugin_disabled")
        val admission = currentCoroutineContext()[PhoneCallAdmission]
        val takeover = UserTakeover.generation
        val manual = manualVersion()
        val arrival = displayGeneration()
        val valid = {
            settings.generation() == epoch && admission?.valid?.invoke() != false &&
                takeover == UserTakeover.generation && !UserTakeover.isActive() &&
                manual == manualVersion() && automatic()
        }
        if (targetBasis != TargetPolicy.Basis.NONE &&
            (targetManual != manual || targetTakeover != takeover)
        ) invalidateTarget()
        return lock.withLock {
            if (!valid()) {
                invalidateTarget()
                return@withLock failure("phone_permission_changed")
            }
            if (localEpoch != epoch) {
                once = null
                localEpoch = epoch
            }
            val grants = settings.sessions.computeIfAbsent(session) { PhoneControlSettings.Session() }
            if (denied || synchronized(grants) { grants.denied }) return@withLock failure("phone_permission_denied")
            when (name) {
                "phone_list_apps" -> {
                    val result = turn.call(name, arguments)
                    if (!AndroidUseConsent.interactive(admission, android, web, schedule != null)) result
                    else result.with(content = AndroidUseConsent.apps(result.content, context.packageManager, currentUser))
                }
                "ask_user", "hand_to_user", "request_confirmation" -> turn.call(name, arguments)
                else -> runPhone(name, arguments, admission, epoch, grants, arrival, valid, requestStartedNs)
            }
        }
    }

    private suspend fun runPhone(
        name: String, arguments: JsonObject, admission: PhoneCallAdmission?, epoch: Long,
        grants: PhoneControlSettings.Session, arrival: Long, valid: () -> Boolean,
        requestStartedNs: Long,
    ): ToolExecution {
        val task = admission?.task
        val expected = admission?.expectedAndroidUse
        val launch = name == "phone_launch_app"
        val command = name == "phone_system_command"
        val observation = name in observations
        if (!android && command) return failure("unsupported")
        if (launch) invalidateTarget()
        var app = if (launch) {
            val pkg = arguments.string("package")?.takeIf { PACKAGE.matches(it) } ?: return failure("invalid_arguments")
            val user = (arguments["user"] as? JsonPrimitive)?.intOrNull ?: currentUser
            PhoneApp(pkg, user)
        } else target
        // Only the signed, lease-bound Android Use channel delegates approval to DSH.
        // Raw tools, SDK, guest devices and scheduled tasks keep their own admission.
        val selected = admission?.cuaApplicationId
        fun selectionMatches(candidate: PhoneApp?): Boolean {
            if (selected == null) return true
            if (candidate == null || !AndroidUseConsent.interactive(admission, android, web, schedule != null)) return false
            val actual = AndroidUseConsent.resolve(context.packageManager, currentUser, candidate.packageName, candidate.user)
            return AndroidUseConsent.matches(name, selected, actual)
        }
        fun matchesSelection(): Boolean = selectionMatches(app)
        // A negotiated first observation identifies the already-authorized app from
        // device metadata instead of requiring launchApp solely to set a target.
        val deferredSelection = app == null && name == "phone_list_elements" && selected != null &&
            expected == null && (admission?.targetMode == "windows" || admission?.targetMode == "state")
        if (!deferredSelection && !matchesSelection()) return failure("phone_permission_changed")
        if (command && deniedCommand) return failure("phone_permission_denied")
        // 有路就用：只有启动应用与系统命令必须走 shell，其余能力无障碍就够。
        // 能力矩阵先行：只有启动应用/系统命令真的缺通道，其余能力（观察/点击/输入/滑动/返回）照常放行。
        if (launch || command) {
            when (probeReady(shellReady)) {
                false -> return capabilitySetupRequired("launch_or_command_without_shell")
                null -> return notReady()
                true -> Unit
            }
        }
        when (probeReady(checkConnection)) {
            null -> return notReady()
            false -> {
                if (!valid()) return failure("phone_permission_changed")
                return if (uncertain && !observation) pending() else setupRequired("not_connected")
            }
            true -> Unit
        }
        if (!valid()) return failure("phone_permission_changed")
        // 观察不需要先有目标 App：没打开 App 时观察应该告诉模型「屏幕是空的，去 launch」，
        // 而不是同样回 no_app_open，把「先观察再动手」变成死循环。
        if (!launch && !command && !observation && app == null) {
            return failure("no_app_open", "手机屏没有前台 App：先用 phone_launch_app(packageName=...) 打开目标 App，再观察或操作。")
        }
        val sessionApproval = schedule == null && (!web || task?.startsWith("u.") == true)
        if (command) {
            val raw = arguments.string("command")?.takeIf { it.isNotBlank() && it.length <= 4_000 }
                ?: return failure("invalid_arguments")
            // 本会话已整体放行、或这条会话已经批准过系统命令:不再逐条问。
            // 之前的 !sessionApproval || ... 在 sessionApproval=false 时恒为真,
            // 让卡片上的「始终允许」对系统命令形同虚设。
            val commandAllowed = settings.sessionAllowed(session) || synchronized(grants) { grants.commands }
            if (!commandAllowed) {
                DeckLog.phone(
                    "command approval session=" + session + " rememberable=" + sessionApproval +
                        " web=" + web + " schedule=" + (schedule != null) + " command=" + visibleCommand(raw),
                )
                if (web) {
                    // 与其它手机操作统一：系统命令也走会话卡片，由 MCP 阻塞等待。
                    val waiting = settings.approvals.request(
                        PhoneCapabilityGroup.SYSTEM_COMMAND,
                        PhoneTarget(context.packageName, currentUser),
                        session, rememberable = sessionApproval,
                    )
                    val decision = PhoneApprovalPrompt.ask(
                        title = context.getString(R.string.phone_permission_title),
                        detail = context.getString(R.string.phone_command_scope) + "：" + visibleCommand(raw),
                        rememberable = sessionApproval,
                        session = session,
                    )
                    pendingApproval = null
                    if (!valid()) return failure("phone_permission_changed")
                    when (decision) {
                        PhoneApprovalPrompt.Decision.Deny -> {
                            settings.approvals.declineOnce(waiting.key)
                            deniedCommand = true
                            return failure("phone_permission_denied")
                        }
                        PhoneApprovalPrompt.Decision.Once -> Unit
                        PhoneApprovalPrompt.Decision.Session -> {
                            synchronized(grants) { grants.commands = true }
                            settings.allowSession(session)
                        }
                    }
                } else {
                    val choice = turn.choosePhonePermission(ConfirmationRequest(
                        IrrevAction.other, context.getString(R.string.phone_command_scope), visibleCommand(raw), null,
                        context.packageName, if (sessionApproval) PhoneApproval.Command else PhoneApproval.CommandOnce,
                    ))
                    if (!valid()) return failure("phone_permission_changed")
                    if (choice == ConfirmChoice.Deny) {
                        deniedCommand = true
                        return failure("phone_permission_denied")
                    }
                    if (choice == ConfirmChoice.Remember && sessionApproval) synchronized(grants) { grants.commands = true }
                }
            }
        } else {
            // 空屏观察（没有前台 App）不需要应用级授权：交给下层返回空屏 + 「先 open」指引。
            val opened = app
            if (selected == null && opened != null && !authorizeApp(opened, name, task, epoch, grants, sessionApproval, valid)) {
                // 授权由 MCP 自己处理：弹窗 + 阻塞本次调用，用户允许后继续执行，
                // 不把 phone_permission_required 交给 agent，也不要求 agent 重试。
                val waiting = pendingApproval ?: return failure(if (valid()) "phone_permission_denied" else "phone_permission_changed")
                val operation = PhoneToolCatalog.groupOf(name)?.let { group ->
                    context.getString(
                        when (group) {
                            PhoneCapabilityGroup.OBSERVE -> R.string.phone_grant_group_observe
                            PhoneCapabilityGroup.INPUT -> R.string.phone_grant_group_input
                            PhoneCapabilityGroup.LAUNCH_APP -> R.string.phone_grant_group_launch
                            PhoneCapabilityGroup.SYSTEM_COMMAND -> R.string.phone_grant_group_system
                        },
                    )
                }.orEmpty()
                val decision = PhoneApprovalPrompt.ask(
                    title = context.getString(R.string.phone_permission_title),
                    detail = if (operation.isEmpty()) scopeDescription(opened) else scopeDescription(opened) + " · " + operation,
                    rememberable = waiting.rememberable,
                    session = session,
                )
                pendingApproval = null
                if (!valid()) return failure("phone_permission_changed")
                val approved = when (decision) {
                    // 拒绝只作用于这一次调用：不写持久授权，下次操作会重新询问。
                    PhoneApprovalPrompt.Decision.Deny -> {
                        settings.approvals.declineOnce(waiting.key)
                        false
                    }
                    // 允许一次：这次调用直接放行，不写任何授权。
                    PhoneApprovalPrompt.Decision.Once -> true
                    // 本次会话都允许：整个应用在本会话内放行（不只是当前能力组）。
                    // 原生卡片第三个按钮叫「始终允许」：真的写成持久授权，不让文案说谎。
                    PhoneApprovalPrompt.Decision.Session -> {
                        val saved = settings.approvals.approve(waiting.key, settings.grants, remember = true) != null
                        if (saved) settings.saveGrants()
                        true
                    }
                }
                if (!approved) return failure("phone_permission_denied")
            }
        }

        if (!observation && uncertain) {
            if (!readAfterUncertain) return pending()
            // 恢复确认同样走会话卡片（Web），SDK 会话才用原生确认。
            val confirmed = if (web) {
                PhoneApprovalPrompt.ask(
                    title = context.getString(R.string.harness_phone_recovery_title),
                    detail = context.getString(R.string.harness_phone_recovery_confirm),
                    rememberable = false,
                    session = session,
                ) != PhoneApprovalPrompt.Decision.Deny
            } else {
                turn.approve(ConfirmationRequest(
                    IrrevAction.other,
                    context.getString(R.string.harness_phone_recovery_title),
                    context.getString(R.string.harness_phone_recovery_confirm),
                    null, app?.packageName ?: context.packageName,
                ))
            }
            if (!valid()) return failure("phone_permission_changed")
            if (!confirmed) return failure("phone_recovery_needs_user")
        }

        var remounted = false
        var readyProbes = 0
        repeat(2) {
            val backend = try {
                prepare(app, observation, launch || command, valid)
            } catch (e: CancellationException) {
                throw e
            } catch (e: PhoneDispatch.Refused) {
                return failure(e.code)
            } catch (e: com.meixu6693.dshdeck.core.device.access.AppAccessDenied) {
                return failure(e.code)
            } catch (_: android.os.RemoteException) {
                PhoneDisplay(displayGeneration(), false)
            }
            if (!valid()) return failure("phone_permission_changed")
            if (!backend.ready) {
                // 准备中只对只读观察做一次短探测；启动、点击等写动作不在这里重试。
                if (observation && readyProbes < 1) {
                    readyProbes += 1
                    kotlinx.coroutines.delay(200)
                    if (!valid()) return failure("phone_permission_changed")
                    return@repeat
                }
                return setupRequired("backend_not_ready:" + (if (observation) "observe" else if (launch) "launch" else if (command) "command" else "action"))
            }
            readyBudgetSpent = true
            if (!observation && !launch && !command &&
                (needsObservation || backend.generation != arrival || backend.generation != observedGeneration)
            ) return failure("phone_screen_changed", "Observe the current screen before using coordinates or element references.")
            var metadata = backend.metadata
            var deferredCandidate: PhoneApp? = null
            if (deferredSelection && metadata == null) {
                val fg = foreground()
                if (fg != null) {
                    val candidate = PhoneApp(fg, currentUser)
                    if (selectionMatches(candidate)) {
                        val observed = androidUseWindow(candidate)
                        if (observed != null) {
                            metadata = observed
                            deferredCandidate = candidate
                        }
                    }
                }
            }
            val current = if (admission?.androidUse == true) normalizeMeta(metadata) else null
            if (admission?.androidUse == true && observation && current == null)
                return failure("phone_metadata_unavailable")
            if (deferredSelection) {
                val candidate = deferredCandidate ?: current?.let { PhoneApp(it.packageName, it.user) }
                if (candidate == null || current == null || current.packageName != candidate.packageName ||
                    current.user != candidate.user || !selectionMatches(candidate)
                ) {
                    if (admission?.targetMode != null) invalidateTarget()
                    return failure("phone_permission_changed")
                }
                app = candidate
                target = candidate
            }
            validateExpected(name, app, expected, current)?.let { code ->
                if (admission?.targetMode != null) invalidateTarget()
                return failure(code, "The device window or target no longer matches the trusted Android Use metadata.")
            }
            if (!valid()) {
                if (admission?.targetMode != null) invalidateTarget()
                return failure("phone_permission_changed")
            }

            if (!matchesSelection()) return failure("phone_permission_changed")
            if (admission?.targetMode == "windows") {
                if (name != "phone_list_elements") return failure("invalid_arguments")
                if (current == null) {
                    invalidateTarget()
                    return failure("phone_metadata_unavailable")
                }
                val previous = targetMeta
                if (previous != null && !current.sameTarget(previous, requireWindow = true)) invalidateTarget()
                val windows = AndroidUseWindowQuery.queryWindows(
                    current, { currentMeta(app) }, { valid() },
                )
                if (windows.content["ok"] != JsonPrimitive(true)) {
                    invalidateTarget()
                    return windows
                }
                return finishPhoneResult(name, app, windows, current)
            }
            val dispatch = PhoneDispatch(app, command, valid, stillConnected) {
                journal.edit().putString(session, name).commit()
            }.also { it.ownsCheck = { admission?.valid?.invoke() != false } }
            // Freeze this call's already-verified current window for the one
            // read that may legitimately discover a replacement window.
            val readTarget = if (name == "phone_list_elements" && admission?.androidUse == true && current != null) {
                PhoneReadTarget(admission, current)
            } else null
            // A newly requested explicit launch is the only non-observation
            // call that may recover after manual control. It is admitted here
            // only after the trusted CUA identity, target package/user,
            // authorization and lease checks above all succeeded.
            val launchRecovery = if (name == "phone_launch_app" && admission?.androidUse == true &&
                !admission.cuaApplicationId.isNullOrBlank() && app != null
            ) {
                PhoneLaunchRecovery(admission, app.packageName, app.user, name, manualVersion())
            } else null
            val targetCtx = if (admission?.targetMode == "input") {
                val action = targetAction(name, arguments) ?: return failure("invalid_arguments")
                if (current == null) {
                    invalidateTarget()
                    return failure("phone_metadata_unavailable")
                }
                pendingTargetAction = action
                TargetValidationContext(current, targetBasis, action, requestStartedNs = requestStartedNs)
                    .also { pendingTargetContext = it }
            } else null
            if (targetCtx != null) {
                targetMeta = targetMeta ?: current
                if (targetManual == null) {
                    targetManual = manualVersion()
                    targetTakeover = UserTakeover.generation
                }
            }
            val result = try {
                var context: CoroutineContext = dispatch
                if (readTarget != null) context = context + readTarget
                if (launchRecovery != null) context = context + launchRecovery
                if (targetCtx != null) context = context + targetCtx
                withContext(context) { turn.call(name, arguments) }
            } catch (e: CancellationException) {
                if (dispatch.sent) recordUncertain()
                else if (admission?.targetMode == "input") invalidateTarget()
                throw e
            } catch (e: PhoneDispatch.Refused) {
                if (admission?.targetMode == "input") invalidateTarget()
                failure(e.code)
            } catch (_: android.os.RemoteException) {
                if (admission?.targetMode == "input") invalidateTarget()
                failure("phone_connection_lost")
            }
            val code = dispatch.refusal ?: result.content.string("error")
            // 屏没建起来（进程重启/助手换过）时，重装一次手机端口再试一次，而不是把 no_app_open 丢给模型。
            if (code == "no_app_open" && backend.ready) {
                if (dispatch.sent) journal.edit().remove(session).commit()
                if (!remounted) {
                    remounted = true
                    Log.i("DeckPhone", "no_app_open, remounting phone display session=$session")
                    return@repeat
                }
                // 重装过一次还是没屏：给模型一个「需要你处理」的明确结论，别再循环。
                Log.i("DeckPhone", "no_app_open after remount, setup required session=$session")
                return setupRequired("retried_no_app_open")
            }
            if (code == "no_app_open") {
                diagNoScreen(name, backend.ready, backend.generation)
                return setupRequired("phone_screen_missing")
            }
            if (launch && dispatch.sent) {
                // 启动中（LAUNCHING）：等前台真正切过去，最多 5 秒。
                val wanted = app?.packageName
                var opened = false
                var waited = 0
                if (wanted != null && stillConnected() && valid()) {
                    while (waited < 5_000 && valid()) {
                        if (foreground() == wanted) {
                            opened = true
                            break
                        }
                        kotlinx.coroutines.delay(200)
                        waited += 200
                    }
                }
                if (opened && wanted != null) {
                    target = app
                    journal.edit().remove(session).commit()
                    uncertain = false
                    val launched = ToolExecution(buildJsonObject {
                        put("ok", true)
                        put("currentApp", wanted)
                        put("launched", true)
                        put("message", "已打开 $wanted")
                    })
                    return finishPhoneResult(name, app, launched, expected)
                }
                // 没切过去：启动已经下发，结果尚未确认。不自动重发启动，
                // 保留不确定记录，交给模型先观察当前屏幕或向用户报告。
                diagLaunch(wanted, waited, stillConnected())
                recordUncertain()
                return pending()
            }
            if (dispatch.sent && (!stillConnected() || code in ambiguousErrors || !valid())) {
                recordUncertain()
                return pending()
            }
            if (dispatch.sent) {
                if (!journal.edit().remove(session).commit()) {
                    recordUncertain()
                    return pending()
                }
                uncertain = false
            }
            if (!valid()) return failure("phone_permission_changed")
            if (!stillConnected() && (launch || command || observation)) return@repeat
            if (dispatch.refusal != null) return failure(code ?: "phone_permission_changed")
            if (admission?.targetMode == "input" && code != null) invalidateTarget()
            val visible = if (app != null && !command) foreground() else null
            if (visible != null && visible != app?.packageName) {
                if (admission?.targetMode != null) invalidateTarget()
                return failure("phone_target_changed")
            }
            if (observation && !result.readable() && app == null) {
                // 空屏观察：给模型一条明确的下一步，而不是让它继续观察同一块空屏。
                val emptied = result.with(content = JsonObject(result.content + ("instruction" to JsonPrimitive(
                    "当前手机屏没有打开的 App。请调用 phone_launch_app(packageName=...) 打开目标 App 后再操作。",
                ))))
                return finishPhoneResult(name, app, emptied, current)
            }
            val stateObservation = admission?.targetMode == "state" && targetObservationUsable(result)
            if (observation && (result.readable() || stateObservation) && stillConnected()) {
                needsObservation = false
                observedGeneration = backend.generation
                if (uncertain) {
                    readAfterUncertain = true
                    val recovered = result.with(content = JsonObject(result.content + ("instruction" to JsonPrimitive(
                        "The previous action may have executed. Check the current page for the result. If it succeeded, finish without repeating it.",
                    ))))
                    return finishPhoneResult(name, app, recovered, current)
                }
            }
            return finishPhoneResult(name, app, result, current)
        }
        return setupRequired("retried_disconnected")
    }

    private fun recordUncertain() {
        uncertain = true
        readAfterUncertain = false
        needsObservation = true
        targetBasis = TargetPolicy.Basis.UNCERTAIN
        targetMeta = null
        pendingTargetAction = null
    }


    /** Web 会话的授权请求：交给会话卡片回答，不挂住模型。 */
    private fun approvalRequired(
        pending: com.meixu6693.dshdeck.core.cap.phone.grant.PhoneApprovalQueue.Pending,
        app: PhoneApp,
    ) = ToolExecution(buildJsonObject {
        put("ok", false)
        put("error", "phone_permission_required")
        put("counts_as_failure", false)
        put("title", context.getString(R.string.phone_permission_title))
        put("detail", scopeDescription(app))
        put("requestKey", pending.key)
        put("rememberable", pending.rememberable)
        put("retry_after_approval", true)
        put("message", "Waiting for the user to approve in this session; retry the same call after they approve.")
    }).also { Log.i("DeckPhone", "permission required: key=${pending.key} group=${pending.group} app=${app.packageName} session=$session") }

    /**
     * 只有真正缺通道的动作才走到这里。结果里带上「现在能做什么 / 缺什么」，
     * 免得 agent 拿一句「需要完成设置」去翻仓库。
     */
    private fun capabilitySetupRequired(reason: String): ToolExecution {
        Log.i("DeckPhone", "phone_setup_required reason=$reason session=$session")
        return failure(
            "phone_setup_required",
            context.getString(R.string.phone_control_setup_message),
        ) {
            put("reason", "capability_unavailable")
            put("title", context.getString(R.string.phone_control_setup_title))
            put("detail", context.getString(R.string.phone_control_setup_detail))
            put("available", JsonArray(listOf("observe", "tap", "type", "scroll", "back").map { JsonPrimitive(it) }))
            put("needs", JsonArray(listOf("launch_app", "system_command").map { JsonPrimitive(it) }))
        }
    }

    private fun setupRequired(reason: String): ToolExecution {
        Log.i("DeckPhone", "phone_setup_required reason=$reason session=$session")
        // 面向模型的文案直接说清「现在缺什么、该先做什么」，别让它再自己猜原因。
        val controlled = setupReason(reason)
        val message = when (controlled) {
            "not_connected" -> "手机助手还没接上：请先完成手机控制连接（设置 › 手机操作），再重试。"
            "backend_not_ready", "phone_screen_missing", "retried_no_app_open", "retried_disconnected" ->
                "手机屏正在准备中：请稍后只重试只读观察，不要重复启动应用或点击。"
            else -> context.getString(R.string.phone_control_setup_required)
        }
        return failure("phone_setup_required", message) { put("reason", controlled) }
    }

    /** 设备对外只返回这组受控原因；任意内部日志文本不进入工具结果。 */
    private fun setupReason(reason: String): String = when {
        reason == "not_connected" -> "not_connected"
        reason.startsWith("backend_not_ready") -> "backend_not_ready"
        reason == "phone_screen_missing" -> "phone_screen_missing"
        reason == "retried_no_app_open" -> "retried_no_app_open"
        reason == "retried_disconnected" -> "retried_disconnected"
        else -> "unknown"
    }

    /**
     * 冷启动后第一次调用最多等 [FIRST_READY_MS] 把手机端口接上：超时（null）立即失败，
     * 恢复协程留在 BuiltinShellManager 的作用域里继续跑，下一次调用直接接上。
     * 已经接上过一次就回到原来的等待长度。
     */
    private suspend fun probeReady(probe: suspend () -> Boolean): Boolean? =
        if (readyBudgetSpent) probe() else withTimeoutOrNull(FIRST_READY_MS) { probe() }

    /** 冷启动时手机端口还没接上：立即回可重试的明确错误，不让调用静默等到宿主超时。 */
    private fun notReady() = failure(
        "phone_unavailable_for_session",
        "The phone is still connecting after a cold start. Retry this call; the connection continues in the background.",
    )

    private suspend fun authorizeApp(
        app: PhoneApp, toolName: String?, task: String?, epoch: Long,
        grants: PhoneControlSettings.Session, sessionApproval: Boolean, valid: () -> Boolean,
    ): Boolean {
        // 用户选过「本次会话都允许」：这个会话的所有手机操作直接放行。
        if (settings.sessionAllowed(session)) return true
        val group = toolName?.let { PhoneToolCatalog.groupOf(it) }
        val grantTarget = PhoneTarget(app.packageName, app.user)
        val grantSource = if (schedule != null) PhoneSource.Schedule else if (web) PhoneSource.Web else PhoneSource.Sdk
        if (group != null) {
            val decision = settings.grants.decide(group, grantTarget, session, grantSource, schedule?.permissionIdentity)
            DeckLog.phone("grant " + decision + " group=" + group + " app=" + app.packageName + " session=" + session)
            when (decision) {
                GrantDecision.AllowAlways, GrantDecision.AllowOnce -> return valid()
                GrantDecision.Deny -> { denied = true; return false }
                GrantDecision.Ask -> Unit
            }
        }
        val taskScope = if (web) task else session
        val scheduleKey = schedule?.permissionIdentity?.takeIf { android }?.let { "$it/${app.key}/secondary" }
        if (scheduleKey != null && settings.remembered(scheduleKey, epoch)) return true
        if (sessionApproval && synchronized(grants) { app.key in grants.targets }) return true
        if (taskScope != null && once == (taskScope to app)) return true
        if (web) {
            // Web 会话一律走会话卡片：没有能力组时按「观察」组登记，避免退回原生确认。
            DeckLog.phone(
                "approval queue tool=" + toolName + " app=" + app.packageName +
                    " group=" + group + " rememberable=" + sessionApproval + " session=" + session,
            )
            pendingApproval = settings.approvals.request(
                group ?: PhoneCapabilityGroup.OBSERVE, grantTarget, session, rememberable = sessionApproval,
            )
            return false
        }
        val kind = when {
            scheduleKey != null -> PhoneApproval.Schedule
            !sessionApproval -> PhoneApproval.ScheduleOnce
            else -> PhoneApproval.Operation
        }
        val scope = scopeDescription(app)
        val choice = turn.choosePhonePermission(ConfirmationRequest(
            IrrevAction.other, schedule?.title.orEmpty(), scope, null, app.packageName, kind,
        ))
        if (!valid()) return false
        when (choice) {
            ConfirmChoice.Deny -> {
                denied = true
                if (sessionApproval) synchronized(grants) { grants.denied = true }
            }
            ConfirmChoice.Once -> if (taskScope != null) once = taskScope to app
            ConfirmChoice.Remember -> when {
                scheduleKey != null -> {
                    if (!settings.remember(scheduleKey, epoch)) return false
                    if (taskScope != null) once = taskScope to app
                }
                sessionApproval -> {
                    synchronized(grants) { grants.targets.add(app.key) }
                    if (group != null) {
                        settings.grants.allowAlways(group, grantTarget)
                        settings.saveGrants()
                    }
                }
                else -> return false
            }
        }
        return choice.approved
    }

    private fun ToolExecution.readable(): Boolean = content["ok"] == JsonPrimitive(true) &&
        content.string("currentApp") != null && content["readable"] != JsonPrimitive(false) &&
        content["protected"] != JsonPrimitive(true) && content["screenChangedDuringRead"] != JsonPrimitive(true) &&
        content["captureError"] == null

    private fun pending() = failure("phone_execution_unconfirmed", context.getString(R.string.phone_execution_unconfirmed))

    /** 手机屏缺失时的现场：写到 App 外部目录，adb 可直接读（不依赖 logcat 缓冲）。 */
    private fun diagNoScreen(tool: String, backendReady: Boolean, generation: Long) {
        runCatching {
            val dir = context.getExternalFilesDir(null) ?: return
            val file = java.io.File(dir, "phone-diag.log")
            if (file.length() > 256 * 1024) file.delete()
            val shell = com.meixu6693.dshdeck.cap.phone.PhoneServices.of(context).hub.shell.value
            file.appendText(
                buildString {
                    appendLine("${java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())} tool=$tool ready=$backendReady gen=$generation")
                    appendLine("  session=$session shell=${shell != null} binderAlive=${shell?.asBinder()?.isBinderAlive}")
                }
            )
        }
    }

    /** 启动等待没等到前台切换时留一份可以回放的现场。 */
    private suspend fun diagLaunch(pkg: String?, waited: Int, connected: Boolean) {
        runCatching {
            val dir = context.getExternalFilesDir(null) ?: return@runCatching
            val file = java.io.File(dir, "phone-diag.log")
            if (file.length() > 256 * 1024) file.delete()
            val now = runCatching { foreground() }.getOrNull()
            val shell = com.meixu6693.dshdeck.cap.phone.PhoneServices.of(context).hub.shell.value
            file.appendText(
                "${java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())} " +
                    "launch pkg=$pkg waited=${waited}ms connected=$connected foreground=$now " +
                    "session=$session shell=${shell != null} binderAlive=${shell?.asBinder()?.isBinderAlive}\n",
            )
        }
    }

    companion object {
        const val JOURNAL = "harness-phone-actions"
        private val PACKAGE = Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+")
        private val observations = setOf("phone_observe", "phone_list_elements", "phone_screenshot")
        private val inputTools = setOf(
            "phone_tap", "phone_scroll", "phone_type_text", "phone_clear_text", "phone_back", "phone_swipe",
        )
        private const val USE_GENERATION_SCALE = 1_000_000L
        /** 冷启动后的首次调用最多等这么久接手机；超时按 phone_unavailable_for_session 快速返回。 */
        private const val FIRST_READY_MS = 12_000L
        private val ambiguousErrors = setOf("operation_failed", "phone_connection_lost", "phone_action_interrupted", "action_failed", "phone_unavailable", "phone_permission_changed", "phone_target_changed")

        private fun visibleCommand(command: String): String = buildString {
            append('"')
            for (ch in command) when {
                ch == '"' || ch == '\\' -> { append('\\'); append(ch) }
                ch.isISOControl() || Character.getType(ch) == Character.FORMAT.toInt() ->
                    append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                else -> append(ch)
            }
            append('"')
        }

        private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

        fun failure(
            code: String,
            message: String? = null,
            extra: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {},
        ) = ToolExecution(buildJsonObject {
            put("ok", false)
            put("error", code)
            put("counts_as_failure", false)
            message?.let { put("message", it) }
            extra()
        })
    }
}
