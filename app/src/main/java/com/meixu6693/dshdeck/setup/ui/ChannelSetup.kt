package com.meixu6693.dshdeck.setup.ui

import android.content.Context
import com.meixu6693.dshdeck.harness.ApprovedHarnessRelease
import com.meixu6693.dshdeck.harness.HarnessChannel
import com.meixu6693.dshdeck.harness.HarnessReleaseCatalog
import com.meixu6693.dshdeck.harness.HarnessRuntime
import com.meixu6693.dshdeck.harness.HarnessSettings
import kotlinx.coroutines.CancellationException

/**
 * 首次打开 DSH 版时的唯一一步:选更新通道(latest / alpha)。
 *
 * 选完就按这个通道准备运行环境:已经装好且通道上没有更新的版本时直接返回 [Plan.Ready];
 * 缺运行环境或通道上有能升上去的版本时返回 [Plan.Install],由界面下载并显示进度。
 * 选择同时写进 [HarnessSettings.updateChannel],和设置页里的「更新通道」是同一项。
 */
internal class ChannelSetup(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 首启这一步走完没有;走完后每次打开直接进 DSH。 */
    val completed: Boolean get() = prefs.getBoolean(KEY_COMPLETED, false)

    /** 当前选中的通道;还没选过时沿用设置里的通道(默认 latest)。 */
    var channel: HarnessChannel
        get() = HarnessChannel.entries.firstOrNull { it.name == prefs.getString(KEY_CHANNEL, null) }
            ?: HarnessSettings(app).updateChannel
        private set(value) {
            prefs.edit().putString(KEY_CHANNEL, value.name).apply()
            HarnessSettings(app).updateChannel = value
        }

    fun choose(value: HarnessChannel) {
        channel = value
    }

    fun markCompleted() {
        prefs.edit().putBoolean(KEY_COMPLETED, true).apply()
    }

    /** 这次进入 DSH 之前要不要先下载运行环境。 */
    suspend fun plan(): Plan {
        val active = HarnessRuntime(app).activeIdentity
        val status = try {
            HarnessReleaseCatalog(app).channels(active)[channel]
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // 查不到发布目录(没网、开发包没有签名密钥等):已经装过运行环境就照常进。
            return if (active != null) Plan.Ready else Plan.Unreachable
        }
        val release = status?.compatible
        return when {
            release == null -> if (active != null) Plan.Ready else Plan.NoRelease
            active == release.runtime -> Plan.Ready
            // 和 HarnessRuntime.install 的校验一致:只装签名目录批准过的转场。
            release.allowsSource(active) -> Plan.Install(release)
            active != null -> Plan.Ready
            else -> Plan.NoRelease
        }
    }

    /** 下载并安装通道上的运行环境;[onProgress] 收到的是已下载字节和总字节。 */
    suspend fun install(release: ApprovedHarnessRelease, onProgress: (Long, Long) -> Unit) {
        HarnessReleaseCatalog(app).install(release, onProgress)
    }

    sealed interface Plan {
        /** 现有运行环境就能用,直接进 DSH。 */
        data object Ready : Plan

        /** 先下载再进。 */
        data class Install(val release: ApprovedHarnessRelease) : Plan

        /** 没装运行环境,这个通道也没有可用的发布。 */
        data object NoRelease : Plan

        /** 没装运行环境,发布目录又连不上。 */
        data object Unreachable : Plan
    }

    private companion object {
        const val PREFS = "channel_setup"
        const val KEY_CHANNEL = "channel"
        const val KEY_COMPLETED = "completed"
    }
}