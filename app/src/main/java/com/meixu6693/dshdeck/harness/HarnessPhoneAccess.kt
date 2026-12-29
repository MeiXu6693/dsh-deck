package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.cap.sandbox.sessionPreferences
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.assistant.AssistantWindow
import com.meixu6693.dshdeck.cap.phone.a11y.launchMainApp
import com.meixu6693.dshdeck.core.action.ConfirmChoice
import com.meixu6693.dshdeck.core.cap.phone.grant.GrantDecision
import com.meixu6693.dshdeck.core.cap.phone.grant.PhoneSource
import com.meixu6693.dshdeck.core.cap.phone.grant.PhoneTarget
import com.meixu6693.dshdeck.core.cap.phone.grant.PhoneToolCatalog
import com.meixu6693.dshdeck.core.agent.ExternalTurn
import com.meixu6693.dshdeck.core.run.ManualControl
import com.meixu6693.dshdeck.core.harness.AndroidUseMetadata
import com.meixu6693.dshdeck.core.harness.AndroidUseWindowGate
import com.meixu6693.dshdeck.core.harness.PhoneCallAdmission
import com.meixu6693.dshdeck.core.harness.PhoneCapabilities
import com.meixu6693.dshdeck.core.harness.PhoneLaunchRecovery
import com.meixu6693.dshdeck.core.harness.PhoneReadTarget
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

internal data class PhoneDisplay(
    val generation: Long,
    val ready: Boolean,
    val metadata: AndroidUseMetadata? = null,
    /** Controlled failure reason for [ready] == false; null means backend_not_ready. */
    val reason: String? = null,
)

/** One authorization boundary for Android phone calls made through either Harness profile. */
internal class HarnessPhoneAccess(
    private val context: Context,
    private val session: String,
    private val turn: ExternalTurn,
    private val schedule: HarnessScheduledAttachment?,
    private val webSession: String?,
    private val android: Boolean,
    private val currentUser: Int,
    private val manualControl: ManualControl,
    private val automatic: () -> Boolean,
    private val displayGeneration: () -> Long,
    private val checkConnection: suspend () -> Boolean,
    /** Used only for the full display and legacy SDK paths. */
    private val shellReady: suspend () -> Boolean = { true },
    private val foreground: suspend () -> String?,
    /** 当前授权屏上有可用应用窗口的最上层包名；仅供 CUA 的 `phone_list_apps.isRunning` 使用。 */
    private val foregroundWindow: suspend () -> String? = foreground,
    private val scopeDescription: (PhoneApp) -> String,
    private val prepare: suspend (PhoneApp?, Boolean, Boolean, () -> Boolean) -> PhoneDisplay,
    private val stillConnected: () -> Boolean,
    private val androidUseWindow: suspend (PhoneApp?) -> AndroidUseMetadata? = { null },
) : ExternalTurn by turn {
    private val webObserver = ManualControl.Observer()
    private val web get() = webSession != null
    private val settings = PhoneControlSettings.get(context)
    override val tools get() = if (web || !android) turn.tools else settings.sdkTools(turn.tools)
    private val journal = context.sessionPreferences(JOURNAL)
    private val lock = Mutex()
    private var target: PhoneApp? = null
    private var once: PhoneApp? = null
    private var localEpoch: Long? = null
    private var denied = false
    private var deniedCommand = false
    private var needsObservation = false
    private var observedGeneration = 0L
    private var uncertain = journal.contains(session)
    private var readAfterUncertain = false
    /** 冷启动后的首次探活已经成功接上手机后，恢复等待回到原来的长度。 */
    private var readyBudgetSpent = false
    private var metaBase: Long? = null
    private var metaEpoch = 0L
    private var lastMeta: AndroidUseMetadata? = null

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
            // Main screenshots come directly from the authorized window, without overlays.
            if (meta.displayId == 0 && source.width == bounds.width && source.height == bounds.height) return result
            if (source.width != meta.displayWidth || source.height != meta.displayHeight) return null
            if (bounds.x == 0 && bounds.y == 0 &&
                source.width == bounds.width && source.height == bounds.height
            ) return result.with(images = listOf(bytes))
            val cropped = Bitmap.createBitmap(source, bounds.x, bounds.y, bounds.width, bounds.height)
            val out = ByteArrayOutputStream()
            val ok = runCatching { cropped.compress(Bitmap.CompressFormat.PNG, 100, out) }.getOrDefault(false)
            cropped.recycle()
            return if (ok) result.with(images = listOf(out.toByteArray())) else null
        } finally {
            source.recycle()
        }
    }

    private suspend fun finishPhoneResult(
        name: String, app: PhoneApp?, result: ToolExecution, expected: AndroidUseMetadata?,
    ): ToolExecution {
        if (result.content["ok"] != JsonPrimitive(true)) return result
        val launch = name == "phone_launch_app"
        val observation = name in observations
        val admission = currentCoroutineContext()[PhoneCallAdmission]
        if (admission?.androidUse != true) return result
        if (!admission.valid()) return failure("phone_permission_changed")
        val input = name in inputTools
        if (!launch && !observation && !input) return result
        if (input) return withDispatched(result)
        if (launch) return withMeta(withDispatched(result), expected)
        val meta = currentMeta(app)
        AndroidUseWindowGate.observationCompletionError(expected, meta)?.let { return failure(it) }
        if (!admission.valid()) return failure("phone_permission_changed")
        checkNotNull(meta)
        val currentApp = (result.content["currentApp"] as? JsonPrimitive)?.content
        if (currentApp != null && currentApp != meta.packageName) return failure("phone_target_changed")
        if (name == "phone_screenshot" || name == "phone_observe") {
            val cropped = cropScreenshot(result, meta) ?: return failure("phone_screenshot_unavailable")
            val content = JsonObject(cropped.content +
                ("width" to JsonPrimitive(meta.bounds.width)) + ("height" to JsonPrimitive(meta.bounds.height)))
            return withMeta(cropped.with(content = content), meta)
        }
        return withMeta(result, meta)
    }

    override suspend fun call(name: String, arguments: JsonObject): ToolExecution {
        val started = System.currentTimeMillis()
        val result = if (web && name !in setOf("ask_user", "hand_to_user", "request_confirmation")) {
            try {
                manualControl.webRequest(webObserver) { callLocked(name, arguments) }
            } catch (_: ManualControl.Interrupted) {
                failure(ManualControl.CHANGED)
            }
        } else callLocked(name, arguments)
        val code = (result.content["error"] as? JsonPrimitive)?.content ?: "ok"
        val elapsed = System.currentTimeMillis() - started
        DeckLog.phone("call $name web=$web elapsed=${elapsed}ms result=$code")
        // Never forward an arbitrary tool name or the provider's free-form failure text.
        val tool = if (PhoneToolCatalog.groupOf(name) != null) name else "other"
        val status = when (code) {
            "ok", "phone_plugin_disabled", "phone_permission_denied", "phone_permission_changed",
            "phone_recovery_needs_user", "phone_helper_unavailable", "phone_timeout" -> code
            else -> "failed"
        }
        DeckLog.event("phone $tool elapsed=${elapsed}ms result=$status")
        return result
    }

    private suspend fun callLocked(name: String, arguments: JsonObject): ToolExecution {
        fun generation() = if (web) settings.webGeneration() else settings.generation()
        val epoch = generation() ?: return failure("phone_plugin_disabled")
        if (!web && android && PhoneToolCatalog.groupOf(name)?.let(settings.grants::isGroupEnabled) == false)
            return failure("phone_permission_denied")
        val admission = currentCoroutineContext()[PhoneCallAdmission]
        val takeover = UserTakeover.generation
        val manual = manualControl.version
        val arrival = displayGeneration()
        val valid = {
            generation() == epoch && admission?.valid?.invoke() != false &&
                takeover == UserTakeover.generation && !UserTakeover.isActive() &&
                manual == manualControl.version && automatic()
        }
        return lock.withLock {
            if (!valid()) return@withLock failure("phone_permission_changed")
            if (localEpoch != epoch) {
                once = null
                localEpoch = epoch
            }
            if (web && !AndroidUseConsent.interactive(admission, android, web, schedule != null))
                return@withLock failure("phone_permission_changed")
            val grants = if (web) null else settings.sessions.computeIfAbsent(session) { PhoneControlSettings.Session() }
            if (denied || (grants != null && synchronized(grants) { grants.denied }))
                return@withLock failure("phone_permission_denied")
            when (name) {
                "phone_list_apps" -> {
                    val result = turn.call(name, arguments)
                    if (!web) return@withLock result
                    val controlsDisplay = settings.webTools().any { it in PhoneCapabilities.inputs }
                    val visible = if (controlsDisplay && settings.operationScreen != "main") result else {
                        // Only the current Android user can launch on the main display.
                        // Never report a running app inferred from a previously bound display.
                        val rows = result.content["apps"] as? JsonArray ?: return@withLock result
                        val local = rows.filterIsInstance<JsonObject>().filter {
                            it["user"] == null || it["user"] == JsonPrimitive(currentUser)
                        }.map { JsonObject(it - "isRunning") }
                        result.with(content = JsonObject(result.content + ("apps" to JsonArray(local))))
                    }
                    val marked = if (controlsDisplay) markForegroundApp(visible) else visible
                    val apps = AndroidUseConsent.apps(marked.content, context.packageManager, currentUser)
                    if (!valid()) failure("phone_permission_changed") else marked.with(content = apps)
                }
                "ask_user", "hand_to_user", "request_confirmation" -> turn.call(name, arguments)
                else -> runPhone(name, arguments, admission, epoch, grants, arrival, valid)
            }
        }
    }

    /**
     * `phone_list_apps` tells DSH which app is already on Deck's authorized display,
     * so cua.getApp does not launch an app the user has already opened.
     *
     * Only an application window that is actually on that display counts as running.
     * A stale/exiting task from an app that was killed (for example, by its own VPN
     * protection) has no usable window and must not suppress the next launch.
     */
    private suspend fun markForegroundApp(result: ToolExecution): ToolExecution {
        if (result.content["ok"] != JsonPrimitive(true)) return result
        val foreground = try {
            foregroundWindow()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return result
        val apps = result.content["apps"] as? JsonArray ?: return result
        return result.with(content = JsonObject(result.content + ("apps" to markRunningApp(apps, foreground))))
    }

    private suspend fun runPhone(
        name: String, arguments: JsonObject, admission: PhoneCallAdmission?, epoch: Long,
        grants: PhoneControlSettings.Session?, arrival: Long, valid: () -> Boolean,
    ): ToolExecution {
        val expected = admission?.expectedAndroidUse
        val launch = name == "phone_launch_app"
        val command = name == "phone_system_command"
        val observation = name in observations
        if (!android && command) return failure("unsupported")
        var app = if (launch) {
            val pkg = arguments.string("package")?.takeIf { PACKAGE.matches(it) } ?: return failure("invalid_arguments")
            val user = (arguments["user"] as? JsonPrimitive)?.intOrNull ?: currentUser
            PhoneApp(pkg, user)
        } else target
        // Only the signed, lease-bound Android Use channel delegates approval to DSH.
        // Raw tools, SDK, guest devices and scheduled tasks keep their own admission.
        val selected = if (web) admission?.cuaApplicationId ?: return failure("phone_permission_changed") else null
        fun selectionMatches(candidate: PhoneApp?): Boolean {
            if (selected == null) return true
            if (candidate == null || !AndroidUseConsent.interactive(admission, android, web, schedule != null)) return false
            val actual = AndroidUseConsent.resolve(context.packageManager, currentUser, candidate.packageName, candidate.user)
            return AndroidUseConsent.matches(name, selected, actual)
        }
        fun matchesSelection(): Boolean = selectionMatches(app)
        // The CUA provider selects an app before any phone_launch_app call when the
        // app is already open. The first observation may therefore discover the
        // authorized app from the device foreground instead of requiring a launch.
        val deferredSelection = app == null &&
            (name == "phone_list_elements" || name == "phone_observe") && expected == null
        val offered = if (web) settings.webTools() else emptySet()
        val basic = web && PhoneCapabilities.isBasicControl(offered)
        if (web && offered.none { it in PhoneCapabilities.inputs }) {
            return primaryAction(name, app, checkNotNull(admission), arrival, valid, ::selectionMatches)
        }
        if (basic && (name !in offered || app?.user?.let { it != currentUser } == true))
            return failure("phone_permission_changed")
        if (!deferredSelection && !matchesSelection()) return failure("phone_permission_changed")
        if (command && deniedCommand) return failure("phone_permission_denied")
        // The full display backend and legacy SDK path require a live helper.
        if (!basic && (launch || command)) {
            when (probeReady(shellReady)) {
                false -> return capabilitySetupRequired("launch_or_command_without_shell")
                null -> return notReady()
                true -> Unit
            }
        }
        if (!basic) when (probeReady(checkConnection)) {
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
        // The Web path has already been authorized through DSH for this signed application.
        if (grants != null) {
            val sessionApproval = schedule == null
            if (command) {
                val raw = arguments.string("command")?.takeIf { it.isNotBlank() && it.length <= 4_000 }
                    ?: return failure("invalid_arguments")
                if (!synchronized(grants) { grants.commands }) {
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
            } else {
                val opened = app
                if (opened != null && !authorizeApp(opened, name, epoch, grants, sessionApproval, valid)) {
                    return failure(if (valid()) "phone_permission_denied" else "phone_permission_changed")
                }
            }
        }

        if (!observation && uncertain) {
            if (!readAfterUncertain) return pending()
            val confirmed = if (webSession != null) {
                val targetPackage = app?.packageName ?: return pending()
                PhoneRecoveryPrompt.ask(webSession, targetPackage)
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
        repeat(2) {
            var backend = try {
                prepare(app, observation, launch || command, valid)
            } catch (e: CancellationException) {
                throw e
            } catch (e: PhoneDispatch.Refused) {
                return failure(e.code)
            } catch (e: com.meixu6693.dshdeck.core.device.access.AppAccessDenied) {
                return failure(e.code)
            } catch (_: android.os.RemoteException) {
                PhoneDisplay(displayGeneration(), false, reason = "not_connected")
            }
            if (!valid()) return failure("phone_permission_changed")
            if (!backend.ready) {
                // The helper/display may still be starting when the first probe
                // lands (for example right after a Shizuku cold start). Nothing
                // has been dispatched yet, so wait and retry only preparation;
                // never replay input here.
                val waitUntil = System.nanoTime() + PREPARE_WAIT_MS * 1_000_000L
                while (valid() && System.nanoTime() < waitUntil) {
                    kotlinx.coroutines.delay(PREPARE_POLL_MS)
                    if (!valid()) return failure("phone_permission_changed")
                    backend = try {
                        prepare(app, observation, launch || command, valid)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: PhoneDispatch.Refused) {
                        return failure(e.code)
                    } catch (e: com.meixu6693.dshdeck.core.device.access.AppAccessDenied) {
                        return failure(e.code)
                    } catch (_: android.os.RemoteException) {
                        PhoneDisplay(displayGeneration(), false, reason = "not_connected")
                    }
                    if (!valid()) return failure("phone_permission_changed")
                    if (backend.ready) break
                }
                if (!backend.ready) {
                    val phase = if (observation) "observe" else if (launch) "launch" else if (command) "command" else "action"
                    val noShell = runCatching {
                        com.meixu6693.dshdeck.cap.phone.PhoneServices.of(context).hub.shell.value == null
                    }.getOrDefault(false)
                    val reason = backend.reason ?: if (noShell) "not_connected" else "backend_not_ready"
                    return setupRequired(when (reason) {
                        "not_connected", "phone_screen_missing" -> reason
                        else -> "backend_not_ready:$phase"
                    })
                }
            }
            readyBudgetSpent = true
            if (!observation && !launch && !command) {
                // An unconfirmed previous action needs a fresh observation of
                // the same window; that is not a window/target change.
                if (needsObservation) {
                    return failure(
                        "phone_execution_unconfirmed",
                        "Observe the current screen before input; the previous action may have executed.",
                    )
                }
                if (backend.generation != arrival || backend.generation != observedGeneration) {
                    return failure("phone_screen_changed", "Observe the current screen before using coordinates or element references.")
                }
            }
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
                    } else if (selected != null) return failure("phone_permission_changed")
                }
            }
            val current = if (admission?.androidUse == true) normalizeMeta(metadata) else null
            if (admission?.androidUse == true && observation && current == null) {
                // A launch that produced no authorized window cannot satisfy the
                // readable-observation recovery used for input actions. Once an
                // observation confirms the absence of that window, keep only
                // the launch fenced off; the next explicit launch is a new
                // decision based on this observation, not a replay.
                if (canClearLaunchJournal(
                        journal.getString(session, null),
                        observation = true,
                        androidUse = true,
                        hasWindow = false,
                    )
                ) {
                    if (!journal.edit().remove(session).commit()) return pending()
                    uncertain = false
                    readAfterUncertain = false
                    needsObservation = false
                }
                return failure(if (expected == null) "phone_app_not_ready" else "phone_metadata_unavailable")
            }
            if (deferredSelection) {
                val candidate = deferredCandidate ?: current?.let { PhoneApp(it.packageName, it.user) }
                if (candidate == null || current == null ||
                    current.packageName != candidate.packageName || current.user != candidate.user ||
                    !selectionMatches(candidate)
                ) return failure("phone_permission_changed")
                app = candidate
                target = candidate
            }
            AndroidUseWindowGate.expectedError(name, app?.packageName, app?.user, expected, current)?.let { code ->
                // Log only equality flags. Never record window content, app or profile identifiers.
                DeckLog.phone("window gate $code appMatch=${expected?.packageName == current?.packageName} " +
                    "userMatch=${expected?.user == current?.user} displayMatch=${expected?.displayId == current?.displayId} " +
                    "instanceMatch=${expected?.displayInstance == current?.displayInstance}")
                return failure(code)
            }
            if (!valid()) return failure("phone_permission_changed")

            if (!matchesSelection()) return failure("phone_permission_changed")
            // A live window listing needs the same signed selection and display checks as a
            // tree read, but must not register a snapshot or acknowledge a previous input.
            if (admission?.windowOnly == true) {
                if (!web || name != "phone_list_elements" || current == null) return failure("invalid_arguments")
                if (!stillConnected() || !valid()) return failure("phone_permission_changed")
                return withMeta(ToolExecution(buildJsonObject {
                    put("ok", true)
                    put("currentApp", current.packageName)
                }), current)
            }
            val fixed = if (!launch && !command && admission != null && current != null) {
                PhoneReadTarget(admission, current)
            } else null
            val dispatch = PhoneDispatch(app, command, { valid() && (!basic || matchesSelection()) }, stillConnected, fixed) {
                // Cancellation can also arrive while waiting for the launched window.
                journal.edit().putString(session, name).commit().also { recorded ->
                    if (recorded) {
                        uncertain = true
                        readAfterUncertain = false
                        if (admission?.androidUse == true) observedGeneration = -1L
                    }
                }
            }
            val selectedApp = app
            val permit = if (launch && selected != null && admission != null && selectedApp != null) {
                dispatch + PhoneLaunchRecovery(admission, selectedApp.packageName, selectedApp.user, name, manualControl.version)
            } else dispatch
            val result = try {
                // The default profile can itself have a nonzero id. The launch tool treats
                // an explicit user as a request for an additional profile.
                val args = if (basic && launch) JsonObject(arguments - "user") else arguments
                withContext(permit) { turn.call(name, args) }
            } catch (e: CancellationException) {
                if (dispatch.sent) recordUncertain()
                throw e
            } catch (e: PhoneDispatch.Refused) {
                failure(e.code)
            } catch (_: android.os.RemoteException) {
                failure("phone_connection_lost")
            } catch (error: Exception) {
                if (dispatch.sent) recordUncertain()
                throw error
            }
            val code = dispatch.refusal ?: result.content.string("error")
            if (basic && !dispatch.sent && name == "phone_tap" && code == "system_input_required")
                return failure("unsupported") { put("reason", "system_input_required") }
            if (basic && !dispatch.sent && (code == "unsupported" || code == "not_scrollable")) {
                when (name) {
                    "phone_tap" -> return failure("unsupported") { put("reason", "no_clickable_control") }
                    "phone_scroll" -> return failure("unsupported") { put("reason", "no_scroll_action") }
                }
            }
            // A missing port may be reattached only before an action has reached Android.
            if (code == "no_app_open") {
                if (dispatch.sent) {
                    recordUncertain()
                    return pending()
                }
                if (!remounted) {
                    remounted = true
                    Log.i("DeckPhone", "no_app_open, remounting phone display")
                    return@repeat
                }
                // 重装过一次还是没屏：给模型一个「需要你处理」的明确结论，别再循环。
                Log.i("DeckPhone", "no_app_open after remount, setup required")
                return setupRequired("retried_no_app_open")
            }
            if (launch && dispatch.sent) {
                // A package name alone also matches its copy in a different Android profile.
                val wanted = app?.packageName
                var confirmed: AndroidUseMetadata? = null
                var opened = false
                var waited = 0
                while (wanted != null && waited < 5_000 && stillConnected() && valid()) {
                    if (admission?.androidUse == true) {
                        confirmed = currentMeta(app)
                        opened = confirmed != null && confirmed.packageName == wanted && confirmed.user == app?.user
                    } else {
                        opened = foreground() == wanted
                    }
                    if (opened) break
                    kotlinx.coroutines.delay(200)
                    waited += 200
                }
                if (opened && wanted != null && valid() && stillConnected() && matchesSelection() &&
                    journal.edit().remove(session).commit()
                ) {
                    target = app
                    uncertain = false
                    val launched = ToolExecution(buildJsonObject {
                        put("ok", true)
                        put("currentApp", wanted)
                        put("launched", true)
                        put("message", "已打开 $wanted")
                    })
                    return finishPhoneResult(name, app, launched, confirmed)
                }
                // 没切过去：启动已经下发，结果尚未确认。不自动重发启动，
                // 保留不确定记录，交给模型先观察当前屏幕或向用户报告。
                Log.i("DeckPhone", "Launch not confirmed after $waited ms")
                recordUncertain()
                return pending()
            }
            if (dispatch.sent && (!stillConnected() || !valid() || result.content["ok"] != JsonPrimitive(true) ||
                    dispatch.refusal != null)
            ) {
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
            if (!stillConnected()) {
                if (dispatch.sent) {
                    recordUncertain()
                    return pending()
                }
                if (launch || command || observation) return@repeat
                return failure("phone_connection_lost")
            }
            if (dispatch.refusal != null) return failure(code ?: "phone_permission_changed")
            val visible = if (app != null && !command) foreground() else null
            if (visible != null && visible != app?.packageName) return failure("phone_target_changed")
            if (observation && !result.readable() && app == null) {
                // 空屏观察：给模型一条明确的下一步，而不是让它继续观察同一块空屏。
                val emptied = result.with(content = JsonObject(result.content + ("instruction" to JsonPrimitive(
                    "当前手机屏没有打开的 App。请调用 phone_launch_app(packageName=...) 打开目标 App 后再操作。",
                ))))
                return finishPhoneResult(name, app, emptied, current)
            }
            val finished = finishPhoneResult(name, app, result, current)
            if (observation && finished.readable() && stillConnected() && valid()) {
                needsObservation = false
                observedGeneration = backend.generation
                if (uncertain) {
                    readAfterUncertain = true
                    return finished.with(content = JsonObject(finished.content + ("instruction" to JsonPrimitive(
                        "The previous action may have executed. Check the current page for the result. If it succeeded, finish without repeating it.",
                    ))))
                }
            }
            return finished
        }
        return setupRequired("retried_disconnected")
    }

    /** The signed interactive channel may use only the primary user and display.
     * No scheduled, SDK, cross-profile, input, capture or shell calls reach this path. */
    private suspend fun primaryAction(
        name: String, requested: PhoneApp?, admission: PhoneCallAdmission, generation: Long,
        valid: () -> Boolean, selected: (PhoneApp) -> Boolean,
    ): ToolExecution {
        val access = (context.applicationContext as DeckApp).appAccess
        fun allowed(candidate: PhoneApp): Boolean =
            valid() && settings.operationScreen == "main" && candidate.user == currentUser &&
                candidate.packageName != context.packageName && !access.sensitiveUi &&
                access.current().denial(candidate.packageName) == null && selected(candidate)
        if (name !in settings.webTools() || !valid()) return failure("phone_permission_changed")
        if (name == "phone_list_elements") {
            fun unreadable(): ToolExecution {
                if (!valid()) return failure("phone_permission_changed")
                if (!(context.applicationContext as DeckApp).phone.displayAccessible())
                    return setupRequired("accessibility_required")
                return failure("phone_metadata_unavailable",
                    "No readable window for this app. Ask the user to bring it to the foreground or share the needed information.")
            }
            val frame = AssistantWindow.read(context, currentUser, generation, admission.windowOnly) {
                allowed(PhoneApp(it, currentUser))
            } ?: return unreadable()
            val meta = checkNotNull(normalizeMeta(frame.metadata))
            val candidate = PhoneApp(meta.packageName, meta.user)
            if (!allowed(candidate)) return failure("phone_permission_changed")
            AndroidUseWindowGate.expectedError(name, candidate.packageName, candidate.user,
                admission.expectedAndroidUse, meta)?.let { return failure(it) }
            if (!admission.windowOnly && frame.text.isBlank()) return unreadable()
            target = candidate
            if (!admission.windowOnly && uncertain) readAfterUncertain = true
            return withMeta(ToolExecution(buildJsonObject {
                put("ok", true)
                put("currentApp", candidate.packageName)
                if (!admission.windowOnly) {
                    put("tree", frame.text)
                    put("snapshotId", java.util.UUID.randomUUID().toString())
                    put("truncated", frame.truncated)
                }
            }), meta)
        }
        if (name != "phone_launch_app" || requested == null || !allowed(requested)) {
            return failure("phone_permission_changed")
        }
        AndroidUseWindowGate.expectedError(name, requested.packageName, requested.user,
            admission.expectedAndroidUse, null)?.let { return failure(it) }
        if (uncertain) {
            if (!readAfterUncertain && "phone_list_elements" in settings.webTools()) return pending()
            if (!PhoneRecoveryPrompt.ask(webSession ?: return pending(), requested.packageName)) {
                return failure("phone_recovery_needs_user")
            }
            if (!allowed(requested)) return failure("phone_permission_changed")
        }
        val dispatch = PhoneDispatch(requested, false, { allowed(requested) },
            { name in settings.webTools() }) { journal.edit().putString(session, name).commit() }
        try {
            if (!launchMainApp(context, requested.packageName, dispatch::mark)) return failure("app_not_found")
        } catch (refusal: PhoneDispatch.Refused) {
            return failure(refusal.code)
        } catch (_: RuntimeException) {
            if (!dispatch.sent) return failure("phone_target_unavailable")
            recordUncertain()
            return pending()
        }
        if (!allowed(requested) || !journal.edit().remove(session).commit()) {
            recordUncertain()
            return pending()
        }
        target = requested
        uncertain = false
        readAfterUncertain = false
        observedGeneration = -1L
        // startActivity acknowledges dispatch, not the presence of a usable window.
        return ToolExecution(buildJsonObject {
            put("ok", true)
            put("dispatched", true)
            put("windowConfirmed", false)
        })
    }

    private fun recordUncertain() {
        uncertain = true
        readAfterUncertain = false
        needsObservation = true
    }


    /**
     * 只有真正缺通道的动作才走到这里。结果里带上「现在能做什么 / 缺什么」，
     * 免得 agent 拿一句「需要完成设置」去翻仓库。
     */
    private fun capabilitySetupRequired(reason: String): ToolExecution {
        Log.i("DeckPhone", "phone_setup_required reason=$reason")
        return failure(
            "phone_setup_required",
            "This phone operation is unavailable. Check the current capabilities in Deck settings.",
        ) {
            put("reason", "capability_unavailable")
            if (web) put("available", JsonArray(settings.webTools().map { JsonPrimitive(it) }))
        }
    }

    private fun setupRequired(reason: String): ToolExecution {
        Log.i("DeckPhone", "phone_setup_required reason=$reason")
        // 面向模型的文案直接说清「现在缺什么、该先做什么」，别让它再自己猜原因。
        val controlled = if (settings.needsAccessibility()) PhoneCapabilities.ACCESSIBILITY_DISCONNECTED else setupReason(reason)
        val message = when (controlled) {
            PhoneCapabilities.ACCESSIBILITY_DISCONNECTED -> context.getString(R.string.phone_access_lost)
            "not_connected" -> "手机助手已断开，请用户检查手机连接。"
            "backend_not_ready" -> "手机屏正在准备中：请稍后再试，不要重复启动应用或点击。"
            "phone_screen_missing" -> "手机屏暂时没有可用窗口：请确认手机已亮屏并解锁后再试。"
            "retried_no_app_open", "retried_disconnected" ->
                "手机屏正在准备中：请稍后只重试只读观察，不要重复启动应用或点击。"
            else -> context.getString(R.string.phone_control_setup_required)
        }
        return failure("phone_setup_required", message) { put("reason", controlled) }
    }

    /** 设备对外只返回这组受控原因；任意内部日志文本不进入工具结果。 */
    private fun setupReason(reason: String): String = when {
        reason == "accessibility_required" -> reason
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
        app: PhoneApp, toolName: String, epoch: Long,
        grants: PhoneControlSettings.Session, sessionApproval: Boolean, valid: () -> Boolean,
    ): Boolean {
        val group = PhoneToolCatalog.groupOf(toolName)
        val grantTarget = PhoneTarget(app.packageName, app.user)
        val grantSource = if (schedule != null) PhoneSource.Schedule else PhoneSource.Sdk
        if (group != null) {
            val decision = settings.grants.decide(group, grantTarget, session, grantSource, schedule?.permissionIdentity)
            DeckLog.phone("permission decision=" + decision + " group=" + group)
            when (decision) {
                GrantDecision.AllowAlways, GrantDecision.AllowOnce -> return valid()
                GrantDecision.Deny -> { denied = true; return false }
                GrantDecision.Ask -> Unit
            }
        }
        val scheduleKey = schedule?.permissionIdentity?.takeIf { android }?.let { "$it/${app.key}/secondary" }
        if (scheduleKey != null && settings.remembered(scheduleKey, epoch)) return true
        if (sessionApproval && synchronized(grants) { app.key in grants.targets }) return true
        if (once == app) return true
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
            ConfirmChoice.Once -> once = app
            ConfirmChoice.Remember -> when {
                scheduleKey != null -> {
                    if (!settings.remember(scheduleKey, epoch)) return false
                    once = app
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
        content["protected"] != JsonPrimitive(true) && content["captureError"] == null

    private fun pending() = failure("phone_execution_unconfirmed", context.getString(R.string.phone_execution_unconfirmed))

    companion object {
        const val JOURNAL = "harness-phone-actions"
        private val PACKAGE = Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+")
        private val observations = PhoneCapabilities.observations
        private val inputTools = PhoneCapabilities.inputs + "phone_swipe"
        private const val USE_GENERATION_SCALE = 1_000_000L
        /** 冷启动后的首次调用最多等这么久接手机；超时按 phone_unavailable_for_session 快速返回。 */
        private const val FIRST_READY_MS = 12_000L
        /** Startup can lag the first probe (Shizuku/helper cold start); wait before failing a not-yet-dispatched call. */
        private const val PREPARE_WAIT_MS = 15_000L
        private const val PREPARE_POLL_MS = 200L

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

/**
 * Whether a session's stored uncertain-action fence may be cleared after an
 * Android Use observation proves there is no target window. Inputs remain
 * fenced until the same window is observed.
 */
internal fun canClearLaunchJournal(
    journalTool: String?,
    observation: Boolean,
    androidUse: Boolean,
    hasWindow: Boolean,
): Boolean = journalTool == "phone_launch_app" && observation && androidUse && !hasWindow

/** Marks the app that currently has a usable window on the authorized display. */
internal fun markRunningApp(apps: JsonArray, foreground: String?): JsonArray {
    if (foreground == null) return apps
    return JsonArray(apps.map { entry ->
        val row = entry as? JsonObject ?: return@map entry
        val packageName = (row["package"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (packageName == foreground && row["user"] == null) {
            JsonObject(row + ("isRunning" to JsonPrimitive(true)))
        } else {
            row
        }
    })
}
