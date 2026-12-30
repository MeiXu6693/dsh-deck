package com.meixu6693.dshdeck.webshell

import com.meixu6693.dshdeck.cap.sandbox.NativeDirectoryMounts
import com.meixu6693.dshdeck.setup.ui.ChannelSetup
import com.meixu6693.dshdeck.harness.DeckLog

import android.content.Context
import android.util.Log
import com.meixu6693.dshdeck.harness.HarnessAccess
import com.meixu6693.dshdeck.harness.HarnessAlarm
import com.meixu6693.dshdeck.harness.HarnessHost
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 正式入口用的 DSH Web host 启动器。
 *
 * WebShell 不再自己拼启动参数:把「打开运行环境 → 起 Web profile → 等到 dsh web 打出带 token 的回环地址」
 * 这三步收在这里,WebShellActivity 只拿 [endpoint] 去加载 WebView。
 *
 * 三步各自对应 [Stage] 的一个阶段,失败抛 [StartFailure],界面据此给出明确的报错文案,
 * 不退回 SDK/ACP/原生 chat,也不输出空白页。
 *
 * 0.2.3-alpha.4 起补了 host 生命周期:地址就绪后继续 awaitExit()，并把最近的启动输出留在
 * [recentLog] 里；页面据此显示「连接已断开 / 重试」，而不是冻在上一帧。
 */
internal class WebShellHost private constructor(
    private val process: HarnessHost.Process,
    val phoneMounts: NativeDirectoryMounts?,
    /** dsh web 打印的带 token 地址;只交给 WebView,不写日志以外的地方。 */
    val endpoint: String,
    initialLog: List<String>,
    val cuaCompatible: Boolean,
    val rescue: Boolean,
) : AutoCloseable {

    /** 就绪时刻：用来区分「起来就跑」和「正常跑了一阵才被环境打死」。 */
    val startedAtMs: Long = System.currentTimeMillis()

    /** host 退出后在这里拿到退出码与关闭原因；-1 表示 awaitExit 本身失败（例如已被强行关闭）。 */
    private val exit = CompletableDeferred<Exit>()

    @Volatile
    private var exitValue: Int? = null

    /** 我们自己发起的关闭原因；null 表示没主动关过（意外退出）。 */
    @Volatile
    private var closingReason: CloseReason? = null

    /** 最近的启动输出（token 已打码）。失败时交给界面，避免只剩一句「没能就绪」。 */
    private val logTail = ArrayDeque(initialLog)

    private val logLock = Any()

    init {
        thread(name = "deck-webshell-host-exit", isDaemon = true) {
            val code = runCatching { process.awaitExit() }.getOrDefault(-1)
            val reason = closingReason
            val uptime = System.currentTimeMillis() - startedAtMs
            Log.i(TAG, "dsh web exited code=" + code + " reason=" + reason + " uptimeMs=" + uptime)
            exitValue = code
            exit.complete(Exit(code, reason, uptime, recentLog(EXIT_LOG_LINES)))
        }
    }

    val webPhoneHostId: String? get() = process.webHostId
    val scheduleControl get() = process.control?.takeIf { !rescue && isAlive() }



    fun isAlive(): Boolean = process.isAlive() && !exit.isCompleted

    /** 挂起直到 host 退出；界面用来从「已连接」切到「断线可重试」。 */
    suspend fun awaitExit(): Exit = exit.await()

    fun exitCodeOrNull(): Int? = exitValue

    /** 我们主动关的原因；null 表示没主动关过。 */
    fun closeReason(): CloseReason? = closingReason

    fun recentLog(limit: Int = 20): List<String> = synchronized(logLock) {
        logTail.toList().takeLast(limit)
    }

    private fun record(line: String) {
        synchronized(logLock) {
            logTail.addLast(line)
            while (logTail.size > LOG_TAIL_LINES) logTail.removeFirst()
        }
    }

    override fun close() = close(CloseReason.Replace)

    /** 主动关闭：幂等，记下原因，退出观察据此判定「是我们关的」。 */
    @Synchronized
    fun close(reason: CloseReason) {
        if (closingReason != null) return
        closingReason = reason
        Log.i(TAG, "closing dsh web host: " + reason + "\n" + Log.getStackTraceString(Throwable()))
        process.close()
    }

    /** Stop the host and wait until its process exit is observed before editing its profile. */
    suspend fun closeAndWait(reason: CloseReason) {
        runCatching { close(reason) }.onFailure { Log.w(TAG, "Failed to close Web host", it) }
        exit.await()
    }

    /** 一次宿主退出的完整描述：退出码、是否我们自己关的、活了多久、最后几行输出。 */
    data class Exit(
        val code: Int,
        val reason: CloseReason?,
        val uptimeMs: Long,
        val lastLines: List<String>,
    ) {
        val expected: Boolean get() = reason != null
    }

    /** 启动阶段;界面按阶段说明是哪儿没就绪。 */
    enum class Stage(val label: String) {
        Runtime("运行环境"),
        Host("DSH Web host"),
        Endpoint("DSH Web 访问地址"),
    }

    /** 启动失败:保留阶段、原始原因和启动日志尾巴,消息直接给用户看。 */
    class StartFailure(
        val stage: Stage,
        val detail: String,
        cause: Throwable? = null,
        val logTail: List<String> = emptyList(),
    ) : IllegalStateException("${stage.label}: $detail", cause)

    companion object {
        private const val TAG = "DeckWebShellHost"

        /** WebShell 与 Web host 共用的 Android 工作区;整台 host 的 DSH 会话都落在这里。 */
        const val WORKSPACE = "c:harness-host"
        const val CWD = "/workspace"

        private const val PROBE_TIMEOUT_MS = 5_000
        private const val LOG_TAIL_LINES = 40

        /** 退出时带给界面的最后几行宿主输出。 */
        private const val EXIT_LOG_LINES = 5

        private val ENDPOINT = Regex("dsh web:\\s*(http://127\\.0\\.0\\.1:\\d+/\\?token=\\S+)")
        private val TOKEN = Regex("token=[^&\\s]+")

        /**
         * 启动 Web profile 并等到访问地址。
         *
         * 任何一步失败都会关掉已经起来的进程,再抛 [StartFailure];调用方不用自己清理。
         * 端口由 DSH 自己分配（HarnessHost 传 --port 0），这里只认回环地址，不假设固定端口。
         */
        suspend fun start(
            context: Context,
            rescue: Boolean = false,
            onSlow: () -> Unit = {},
            onProgress: (Stage, Float) -> Unit = { _, _ -> },
        ): WebShellHost {
            val app = context.applicationContext
            // 首启只选了更新通道；DSH Web 在页面里自己配服务商，这里不要求原生服务商。
            val started = android.os.SystemClock.elapsedRealtime()
            fun elapsed(stage: String) = android.util.Log.i("DeckStart", "$stage elapsedMs=${android.os.SystemClock.elapsedRealtime() - started}")
            onProgress(Stage.Runtime, 0f)
            val sandbox = stage(Stage.Runtime) {
                // 正在解运行环境时把真实百分比透出去；已经装好就直接进下一步。
                HarnessAccess.sandbox(app) { fraction -> onProgress(Stage.Runtime, fraction) }
            }
            elapsed("runtime")
            onProgress(Stage.Host, 0f)
            val phoneMounts = NativeDirectoryMounts.snapshot(app)
            val setup = ChannelSetup(app)
            val initialWorkspace = if (rescue) null else setup.pendingWorkspace
            val process = stage(Stage.Host) {
                HarnessHost(app, sandbox).open(
                    workspace = WORKSPACE,
                    cwd = CWD,
                    environment = emptyMap(),
                    profile = HarnessHost.Profile.Web,
                    sharedWorkspaces = true,
                    phoneMounts = phoneMounts,
                    protectedChannels = initialWorkspace?.let { mapOf("initialWorkspace" to it) }.orEmpty(),
                    rescue = rescue,
                )
            }
            elapsed("spawn")
            onProgress(Stage.Host, 1f)
            onProgress(Stage.Endpoint, 0f)
            val tail = ArrayDeque<String>()
            var compatible = !rescue
            val onLine: (String) -> Unit = { line ->
                if (line == HarnessAlarm.CHANGED) HarnessAlarm.refresh(app)
                synchronized(tail) {
                    if (line.trim() == "[deck-cua-compat] unavailable") compatible = false
                    if (line.startsWith("[deck-start] nodeMs=")) elapsed("preloaded")
                    if (line.startsWith("dsh inspector:")) elapsed("inspectorReady")
                    tail.addLast(redact(line))
                    while (tail.size > LOG_TAIL_LINES) tail.removeFirst()
                }
            }
            val host = try {
                val endpoint = stage(Stage.Endpoint) {
                    awaitWebReady(readEndpoint(process, onLine), process::isAlive, onSlow) { url ->
                        ShellProbe.checkEndpoint(url, PROBE_TIMEOUT_MS).isSuccess
                    }
                }
                if (initialWorkspace != null) setup.workspaceDelivered()
                synchronized(tail) { WebShellHost(process, phoneMounts, endpoint, tail.toList(), compatible, rescue) }
            } catch (failure: Throwable) {
                // The exit observer only exists after startup. Keep the old job alive until cleanup finishes.
                runCatching { process.close() }.onFailure { failure.addSuppressed(it) }
                if (process.isAlive()) process.awaitExit()
                if (failure is CancellationException) throw failure
                val staged = failure as? StartFailure
                throw if (staged == null) {
                    StartFailure(Stage.Endpoint, failure.message ?: failure.javaClass.simpleName, failure, synchronized(tail) { tail.toList() })
                } else {
                    StartFailure(staged.stage, staged.detail, staged.cause, synchronized(tail) { tail.toList() })
                }
            }
            elapsed("endpoint")
            onProgress(Stage.Endpoint, 1f)
            elapsed("probeReady")
            if (!rescue) (app as? com.meixu6693.dshdeck.DeckApp)?.appScope?.launch(Dispatchers.IO) {
                try {
                    com.meixu6693.dshdeck.cap.sandbox.LegacyAppine.finishRemoval(app)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    Log.w(TAG, "Appine removal will resume on next start")
                }
                try {
                    com.meixu6693.dshdeck.harness.HarnessNpmInstaller(app).pruneReleases(process.selection)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (failure: Exception) {
                    Log.w(TAG, "Old DSH releases will be checked on next start", failure)
                }
            }
            Log.i(TAG, "dsh web ready on " + redact(host.endpoint))
            return host
        }

        private suspend fun <T> stage(stage: Stage, block: suspend () -> T): T = try {
            block()
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Throwable) {
            throw StartFailure(stage, failure.message ?: failure.javaClass.simpleName, failure)
        }

        /** 持续读取 stdout。就绪提醒不关闭进程或中断读流。 */
        private fun readEndpoint(process: HarnessHost.Process, onLine: (String) -> Unit): CompletableDeferred<String> {
            drain(process.stderr, "stderr", onLine)
            val endpoint = CompletableDeferred<String>()
            val reader = BufferedReader(InputStreamReader(process.stdout))
            thread(name = "deck-webshell-host-stdout", isDaemon = true) {
                runCatching {
                    while (true) {
                        val line = reader.readLine() ?: break
                        onLine(line)
                        Log.i(TAG, redact(line))
                        DeckLog.runtime("dsh-web " + redact(line))
                        if (endpoint.isCompleted) continue
                        ENDPOINT.find(line)?.let { hit -> endpoint.complete(hit.groupValues[1]) }
                    }
                }.onFailure { failure ->
                    if (!endpoint.isCompleted) endpoint.completeExceptionally(failure)
                }
                if (!endpoint.isCompleted) {
                    endpoint.completeExceptionally(IllegalStateException("进程在打印访问地址前就退出了"))
                }
            }
            return endpoint
        }

        /** 把另一路输出持续读掉,避免宿主写 stdout/stderr 写满后卡住。 */
        private fun drain(stream: InputStream, name: String, onLine: (String) -> Unit) {
            thread(name = "deck-webshell-host-" + name, isDaemon = true) {
                runCatching {
                    BufferedReader(InputStreamReader(stream)).forEachLine { line ->
                        onLine(line)
                        Log.i(TAG, redact(line))
                        DeckLog.runtime("dsh-web " + redact(line))
                    }
                }
            }
        }

        /** 访问地址里有一次性 token,日志里一律打码。 */
        private fun redact(line: String): String =
            if (line.startsWith("dsh inspector:")) "dsh inspector: ready" else TOKEN.replace(line, "token=***")
    }
}

/** 谁、为什么关掉了 DSH Web host。非 null 的关闭原因（expected）不提示用户。 */
internal enum class CloseReason {
    /** 页面重试/重建前的收尾。 */
    Retry,

    /** 用户完全退出 Deck。 */
    Quit,

    /** 用户从最近任务移除 Deck，空闲宿主不再常驻。 */
    TaskRemoved,

    /** 启动流程失败后的清场。 */
    BootFailed,

    /** 就绪探测没通过。 */
    ProbeFailed,

    DirectoryChange,

    /** 换一台宿主/替换进程。 */
    Replace,
}
