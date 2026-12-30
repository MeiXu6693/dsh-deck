package com.meixu6693.dshdeck.webshell

import android.content.Context
import android.util.Log
import com.meixu6693.dshdeck.harness.DeckLog
import com.meixu6693.dshdeck.harness.HarnessHost
import com.meixu6693.dshdeck.settings.FeatureFlags
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** DSH Web host 在进程里的状态。界面与通知都只观察这一个流。 */
internal sealed interface HostState {
    /** 没有宿主，也不在起。 */
    data object Stopped : HostState

    /** 正在解运行环境 / 起 node / 等访问地址；自动恢复时也是这个状态。 */
    data class Starting(
        val stage: WebShellHost.Stage = WebShellHost.Stage.Runtime,
        val progress: Float = 0f,
        val slow: Boolean = false,
        val rescue: Boolean = false,
    ) : HostState

    /** 地址就绪，并通过了一次真实 HTTP 探测。 */
    data class Ready(val endpoint: String, val startedAtMs: Long, val rescue: Boolean = false) : HostState

    /** 启动失败（运行环境、host、访问地址任一阶段）；不做自动重试。 */
    data class Failed(val title: String, val detail: String, val hint: String) : HostState

    /** 宿主退出。exit.expected 为 true 表示是我们自己关的，界面不应提示。 */
    data class Exited(val exit: WebShellHost.Exit) : HostState
}

/**
 * 进程级的 DSH Web host 持有者。
 *
 * 以前 host 由 WebShellActivity 自己起、自己关：页面重建就重来，通知也跟着页面走。
 * 现在宿主只有这一份，Activity 和通知服务都只是观察者：
 * - 同一时间只允许一次启动（[ensureStarted] 单飞）；
 * - 意外退出先按 [hostExitAction] 分类：可恢复的自动重启一次，其余如实报出来；
 * - 只有这里会关宿主，关闭原因写进状态，避免「自己关的也提示」。
 */
internal object WebShellHostKeeper {
    private const val TAG = "DeckHostKeeper"

    private val lifecycle = HostRestart(CoroutineScope(SupervisorJob() + Dispatchers.IO))
    private val lock = Any()

    private val _state = MutableStateFlow<HostState>(HostState.Stopped)
    val state: StateFlow<HostState> = _state.asStateFlow()

    private var host: WebShellHost? = null
    private val job get() = lifecycle.owner
    private var stopWaiters = 0

    fun current(): WebShellHost? = synchronized(lock) { host }

    fun isActive(): Boolean = synchronized(lock) {
        lifecycle.stopping || job?.isActive == true ||
            _state.value is HostState.Ready || _state.value is HostState.Starting
    }

    /** Stop the host and wait for its exit before a profile edit; callers restore it afterwards. */
    suspend fun stopAndWait(context: Context, reason: CloseReason) {
        val app = context.applicationContext
        val cleanup = synchronized(lock) {
            stopWaiters++
            stopLocked(app, reason).also { _state.value = HostState.Stopped }
        }
        try {
            check(withTimeoutOrNull(10_000L) { cleanup.await() } != null) { "旧的 DSH 服务尚未退出" }
        } finally {
            synchronized(lock) { stopWaiters-- }
        }
    }

    /** Entering via either Activity may start an idle host, but must preserve an explicit failure. */
    fun startForEntry(context: Context) {
        when (state.value) {
            HostState.Stopped, is HostState.Exited -> ensureStarted(context)
            is HostState.Ready -> if (current()?.isAlive() == true) WebShellKeepAliveService.start(context)
            else -> Unit
        }
    }

    /** 确保宿主已经起来；已经在跑、正在起都不重复启动。 */
    fun ensureStarted(context: Context) {
        val app = context.applicationContext
        val running = synchronized(lock) {
            if (stopWaiters > 0 || FeatureFlags.get(app).quitRequested()) return
            if (_state.value is HostState.Ready) {
                true
            } else if (job?.isActive == true) {
                false
            } else {
                startLocked(app)
                false
            }
        }
        // 宿主已经就绪：顺手把常驻通知补回来，服务被系统收掉过也不影响。
        if (running) WebShellKeepAliveService.start(app)
    }

    /** 用户主动重连：先收干净旧的，再启动；自动恢复额度重置。 */
    fun restart(context: Context, reason: CloseReason = CloseReason.Retry) {
        val app = context.applicationContext
        synchronized(lock) {
            if (stopWaiters > 0 || FeatureFlags.get(app).quitRequested()) return
            stopLocked(app, reason)
            startLocked(app)
        }
    }

    fun stop(context: Context, reason: CloseReason): Job = synchronized(lock) {
        stopLocked(context.applicationContext, reason).also { _state.value = HostState.Stopped }
    }

    private fun stopLocked(app: Context, reason: CloseReason): Deferred<Unit> {
        val running = host
        host = null
        return lifecycle.stop {
            if (running != null) {
                DeckLog.event("host stop ${reason.name}")
                running.closeAndWait(reason)
            }
            WebShellKeepAliveService.stop(app)
        }
    }

    private fun startLocked(app: Context, rescue: Boolean = false) {
        lifecycle.start(onTimeout = { owner ->
            synchronized(lock) {
                if (job === owner) _state.value = HostState.Failed(
                    "重启超时", "旧的 DSH 服务尚未退出", "请稍后重试。"
                )
            }
        }) { runHost(app, rescue) }
        _state.value = HostState.Starting(rescue = rescue)
    }

    /** Re-check the state on tap. A delayed click must never replace a ready host. */
    fun startDefaults(context: Context) {
        val app = context.applicationContext
        synchronized(lock) {
            if (stopWaiters > 0 || FeatureFlags.get(app).quitRequested()) return
            val current = _state.value as? HostState.Starting ?: return
            if (!current.slow || current.rescue) return
            stopLocked(app, CloseReason.Replace)
            startLocked(app, rescue = true)
        }
    }

    private suspend fun runHost(app: Context, useDefaults: Boolean = false) {
        var autoRecovered = false
        var rescue = useDefaults
        val owner = requireNotNull(currentCoroutineContext()[Job])
        while (currentCoroutineContext().isActive) {
            val startMs = android.os.SystemClock.elapsedRealtime()
            val started = try {
                synchronized(lock) {
                    if (job !== owner) return
                    _state.value = HostState.Starting(rescue = rescue)
                }
                // 前台服务等宿主就绪后再起：首启要解压 runtime，主线程还在搭 WebShell，
                // 先 startForegroundService 会让 onCreate 排在 10s 超时之后（Android 12 直接杀进程）。
                DeckLog.event("host start rescue=$rescue")
                WebShellHost.start(app, rescue, onSlow = {
                    synchronized(lock) {
                        val current = _state.value as? HostState.Starting
                        if (job === owner && current != null) _state.value = current.copy(slow = true)
                    }
                }) { stage, local ->
                    synchronized(lock) {
                        if (job === owner) {
                            _state.value = HostState.Starting(stage, StartupProgress.global(stage, local), rescue = rescue)
                        }
                    }
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Throwable) {
                currentCoroutineContext().ensureActive()
                val stage = (failure as? WebShellHost.StartFailure)?.stage
                DeckLog.event("host failed stage=$stage type=${(failure.cause ?: failure).javaClass.simpleName}")
                if (!rescue && failure is WebShellHost.StartFailure &&
                    (failure.stage == WebShellHost.Stage.Endpoint || failure.cause is HarnessHost.ProfileUnavailable)
                ) {
                    rescue = true
                    Log.w(TAG, "Web profile failed, trying DSH's default Web template")
                    continue
                }
                Log.e(TAG, "dsh host start failed at " + (failure as? WebShellHost.StartFailure)?.stage)
                synchronized(lock) {
                    if (job !== owner) return
                    _state.value = failureState(failure, rescue)
                }
                WebShellKeepAliveService.stop(app)
                return
            }
            val accepted = synchronized(lock) {
                if (job !== owner || !owner.isActive) false else {
                    host = started
                    _state.value = HostState.Ready(started.endpoint, started.startedAtMs, rescue)
                    true
                }
            }
            if (!accepted) {
                withContext(NonCancellable) { started.closeAndWait(CloseReason.Replace) }
                return
            }
            DeckLog.event("host ready elapsed=${android.os.SystemClock.elapsedRealtime() - startMs}ms")
            Log.i(TAG, "dsh host ready at " + started.startedAtMs)
            // 宿主就绪、主线程已空出来，再起常驻通知；此时不会再撞 Android 12 的 FGS 超时。
            WebShellKeepAliveService.start(app)

            val exit = try {
                coroutineScope {
                    val watcher = started.phoneMounts?.let { mounts ->
                        launch(Dispatchers.IO) {
                            mounts.awaitChange(app)
                            started.close(CloseReason.DirectoryChange)
                        }
                    }
                    try { started.awaitExit() } finally { watcher?.cancel() }
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Throwable) {
                Log.w(TAG, "dsh host exit could not be observed", failure)
                null
            }
            val ours = synchronized(lock) {
                if (host === started) {
                    host = null
                    true
                } else {
                    false
                }
            }
            // 已被 stop/restart 收走：状态由关闭方负责，这里什么都不做
            if (!ours) return
            // Release the old phone channel even when DSH exited by itself.
            withContext(NonCancellable) { started.closeAndWait(CloseReason.Replace) }
            if (exit?.reason == CloseReason.DirectoryChange) {
                autoRecovered = false
                continue
            }
            val uptime = exit?.uptimeMs ?: (System.currentTimeMillis() - started.startedAtMs)
            val code = exit?.code ?: -1
            DeckLog.event("host exit code=$code uptime=${uptime}ms")
            // A plugin can crash just after DSH printed its URL and passed the first probe.
            if (!rescue && exit != null && !exit.expected && uptime < HEALTHY_UPTIME_MS) {
                rescue = true
                continue
            }
            val action = if (rescue && exit?.expected != true) HostExitAction.Report
                else hostExitAction(exit?.reason != null, uptime)
            if (action == HostExitAction.RecoverOnce && !autoRecovered) {
                autoRecovered = true
                Log.i(TAG, "dsh host exited code=" + code + " after " + uptime + "ms; restarting once")
                delay(300)
                continue
            }
            val result = if (action == HostExitAction.Expected) HostState.Stopped
                else HostState.Exited(exit ?: fallbackExit(started, code, uptime))
            synchronized(lock) {
                if (job !== owner) return
                _state.value = result
            }
            WebShellKeepAliveService.stop(app)
            return
        }
    }

    /** 退出观察失败时（例如被人强行收掉）也给它一份可展示的退出信息。 */
    private fun fallbackExit(hosted: WebShellHost, code: Int, uptimeMs: Long): WebShellHost.Exit =
        WebShellHost.Exit(code, hosted.closeReason(), uptimeMs, hosted.recentLog(5))

    /** 启动失败按阶段说清楚哪儿没就绪，并保留启动日志尾巴。 */
    private fun failureState(failure: Throwable, rescue: Boolean): HostState.Failed {
        val staged = failure as? WebShellHost.StartFailure
        val tail = staged?.logTail?.takeLast(6).orEmpty()
        val detail = buildString {
            append(staged?.detail ?: failure.message ?: failure.javaClass.simpleName)
            if (tail.isNotEmpty()) {
                append("\n\n")
                append(tail.joinToString("\n"))
            }
        }
        return HostState.Failed(
            title = if (rescue) "救援模式启动失败" else staged?.let { it.stage.label + "没能就绪" } ?: "WebShell 启动失败",
            detail = detail,
            hint = if (rescue) "原配置已保留。可修复配置后重试。" else "请检查运行环境后重试。",
        )
    }
}
