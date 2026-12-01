package com.meixu6693.dshdeck.setup.ui

import android.content.Context
import com.meixu6693.dshdeck.harness.HarnessChannel
import com.meixu6693.dshdeck.harness.HarnessNpmInstaller
import com.meixu6693.dshdeck.harness.HarnessPluginBootstrap
import com.meixu6693.dshdeck.harness.HarnessRuntime
import com.meixu6693.dshdeck.harness.HarnessSettings
import com.meixu6693.dshdeck.harness.deckInstallLog
import kotlinx.coroutines.CancellationException

/**
 * 首次打开时选择 DSH 更新通道并准备运行环境。
 *
 * 选完就按这个通道准备运行环境:npm 上的版本和已装的一致就直接返回 [Plan.Ready];
 * 没装或版本不同时返回 [Plan.Install],由界面下载并显示进度。
 * 选择同时写进 [HarnessSettings.updateChannel],和设置页里的「版本通道」是同一项。
 */
internal class ChannelSetup(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 用户完成首次引导后，下次直接进入 DSH。 */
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

    /** 这次进入 DSH 之前要不要先下载运行环境。只问 npm:目录那条通路已退役。 */
    suspend fun plan(): Plan {
        val runtime = HarnessRuntime(app)
        val active = runtime.activeIdentity
        val version = try {
            kotlinx.coroutines.withTimeoutOrNull(50_000) {
                HarnessNpmInstaller(app).resolveVersion(channel)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        }
        if (version == null) {
            // 断网/镜像不可用/超时:已经装过运行环境就照常进。
            deckInstallLog(app, "plan resolve failed channel=" + channel.tag)
            return if (active != null) Plan.Ready else Plan.Unreachable
        }
        return if (active?.version == version && HarnessPluginBootstrap.hasInstalledPlugins(runtime.active())) {
            Plan.Ready
        } else Plan.Install(version)
    }

    sealed interface Plan {
        /** 现有运行环境就能用,直接进 DSH。 */
        data object Ready : Plan

        /** 先按这个 npm 版本下载,再进。 */
        data class Install(val version: String) : Plan

        /** 没装运行环境,npm 又连不上。 */
        data object Unreachable : Plan
    }

    private companion object {
        const val PREFS = "channel_setup"
        const val KEY_CHANNEL = "channel"
        const val KEY_COMPLETED = "completed"
    }
}
