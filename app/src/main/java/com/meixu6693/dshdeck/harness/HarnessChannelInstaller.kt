package com.meixu6693.dshdeck.harness

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * 把一个运行时通道(latest / alpha)的官方 npm 包下载并替换到本机。
 *
 * 只走 npm:解析 dist-tag -> 下载 Node musl -> 沙箱里 npm install @deepseek-ai/dsh
 * -> adopt 成当前运行时。签名发布目录(harness-catalog)不再参与这个入口:它只登记
 * 官方 harness 构建的版本,自建包和未发版通道在那里查不到。
 *
 * Web 设置页(dsh-deck-bridge)通过 DeckShellBridge 读 snapshot、点通道时调 start;下载跑在
 * 进程级 scope 里,页面关掉或 Activity 重建都不会中断。
 */
internal object HarnessChannelInstaller {
    internal enum class Phase { Idle, Checking, Downloading, Installing, Done, Failed }

    internal data class Snapshot(
        val phase: Phase = Phase.Idle,
        val channel: String = HarnessChannel.Latest.tag,
        val received: Long = 0,
        val total: Long = 0,
        val version: String = "",
        val message: String = "",
    ) {
        val busy: Boolean
            get() = phase == Phase.Checking || phase == Phase.Downloading || phase == Phase.Installing
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateFlow = MutableStateFlow(Snapshot())
    private var job: Job? = null

    /** 页面轮询用:读当前进度,不触发任何网络。 */
    fun snapshot(): Snapshot = stateFlow.value

    /**
     * 开始后台替换，已安装的通道随运行时采用成功后才改变。
     * @return false 表示已有任务在跑。
     */
    fun start(context: Context, channel: HarnessChannel): Boolean = synchronized(DeckUpdateCoordinator) {
        val app = context.applicationContext
        if (job?.isActive == true || DeckUpdateCoordinator.npmBusy()) return@synchronized false
        stateFlow.value = Snapshot(phase = Phase.Checking, channel = channel.tag)
        job = scope.launch {
            try {
                replace(app, channel)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                android.util.Log.e("DeckChannelInstaller", "channel replace failed", failure)
                stateFlow.value = stateFlow.value.copy(
                    phase = Phase.Failed,
                    message = failure.message?.takeIf { it.isNotBlank() } ?: "下载或替换失败",
                )
            }
        }
        true
    }

    private suspend fun replace(context: Context, channel: HarnessChannel) {
        val runtime = HarnessRuntime(context)
        val installer = HarnessNpmInstaller(context)
        val version = installer.resolveVersion(channel)
        val active = runtime.activeIdentity
        if (active?.version == version && installer.webPluginsAreCurrent(runtime.active())) {
            runtime.recordChannel(active, channel)
            HarnessSettings(context).updateChannel = channel
            stateFlow.value = Snapshot(
                phase = Phase.Done,
                channel = channel.tag,
                version = version,
                message = "已是最新版本 " + version,
            )
            return
        }
        val installed = installer.install(channel, version) { phase, progress ->
            stateFlow.value = when (phase) {
                HarnessNpmInstaller.Phase.Preparing -> Snapshot(
                    phase = Phase.Installing,
                    channel = channel.tag,
                    version = version,
                    message = "正在准备本地运行环境",
                )
                HarnessNpmInstaller.Phase.Installing -> Snapshot(
                    phase = Phase.Installing,
                    channel = channel.tag,
                    version = version,
                    message = context.getString(
                        com.meixu6693.dshdeck.R.string.channel_setup_npm_counts,
                        progress.metadata, progress.archives, progress.unpacked,
                    ),
                )
                HarnessNpmInstaller.Phase.Done -> Snapshot(
                    phase = Phase.Installing,
                    channel = channel.tag,
                    version = version,
                    message = "正在收尾",
                )
            }
        }
        // WebShell 宿主还指着旧目录:跑着的话重启一次,新运行时才真正生效。
        val running = runCatching {
            com.meixu6693.dshdeck.webshell.WebShellHostKeeper.current()
        }.getOrNull() != null
        if (running) {
            runCatching { com.meixu6693.dshdeck.webshell.WebShellHostKeeper.restart(context) }
        }
        stateFlow.value = Snapshot(
            phase = Phase.Done,
            channel = channel.tag,
            version = installed,
            message = "已切换到 " + installed,
        )
    }
}
