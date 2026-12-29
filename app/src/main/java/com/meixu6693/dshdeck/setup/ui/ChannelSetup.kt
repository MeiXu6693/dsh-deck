package com.meixu6693.dshdeck.setup.ui

import android.content.Context
import com.meixu6693.dshdeck.cap.sandbox.NativeDirectoryMounts
import com.meixu6693.dshdeck.cap.sandbox.GuestBackend
import com.meixu6693.dshdeck.harness.HarnessChannel
import com.meixu6693.dshdeck.harness.HarnessNpmInstaller
import com.meixu6693.dshdeck.harness.HarnessRuntime
import com.meixu6693.dshdeck.harness.HarnessSettings
import com.meixu6693.dshdeck.harness.deckInstallLog
import kotlinx.coroutines.CancellationException

/**
 * 首次打开时选择 DSH 更新通道并准备运行环境。
 *
 * 版本和适用的依赖锁均匹配时返回 [Plan.Ready]，否则由界面准备运行环境。
 */
internal class ChannelSetup(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 用户完成首次引导后，下次直接进入 DSH。 */
    val localSetupDone: Boolean get() = prefs.getBoolean(KEY_COMPLETED, false)
    val completed: Boolean get() = localSetupDone && HarnessRuntime(app).reusableIdentity != null

    /** 本机和远程共用首次授权步骤。已有本机配置的用户无需重新授权。 */
    val deviceSetupDone: Boolean get() = prefs.getBoolean(KEY_DEVICE_SETUP, false) || localSetupDone

    fun finishDeviceSetup() {
        prefs.edit().putBoolean(KEY_DEVICE_SETUP, true).apply()
    }

    /** 当前选中的通道;还没选过时沿用设置里的通道(默认 latest)。 */
    private val channelKey = if (GuestBackend.selected == GuestBackend.Appine) KEY_CHANNEL else "janux-channel"

    var channel: HarnessChannel
        get() = HarnessChannel.entries.firstOrNull { it.name == prefs.getString(channelKey, null) }
            ?: HarnessSettings(app).updateChannel
        private set(value) {
            prefs.edit().putString(channelKey, value.name).apply()
        }

    fun choose(value: HarnessChannel) {
        channel = value
    }

    // 只在首次确认和 Web 宿主就绪之间交接选择，绝不作为后续启动的工作区偏好。
    private val pendingKey get() = "$channelKey-pending-workspace"
    // 旧版 App 兼容：在首次确认后、宿主首次接收前升级。旧 APK 退出使用后删除路径转换。
    val pendingWorkspace: String? get() = prefs.getString(pendingKey, null)?.let { path ->
        val old = NativeDirectoryMounts.OLD_PHONE_STORAGE_ROOT
        if (path.startsWith("$old/")) NativeDirectoryMounts.PHONE_STORAGE_ROOT + path.removePrefix(old) else path
    }

    fun markCompleted(workspace: String?) {
        check(prefs.edit().putBoolean(KEY_COMPLETED, true).putString(pendingKey, workspace).commit())
    }

    fun workspaceDelivered() {
        prefs.edit().remove(pendingKey).apply()
    }

    /** 这次进入 DSH 之前要不要先下载运行环境。只问 npm:目录那条通路已退役。 */
    suspend fun plan(): Plan {
        val runtime = HarnessRuntime(app)
        val active = runtime.reusableIdentity
        if (active == null) {
            // Repair the selected version even when the registry tag has moved.
            runtime.activeIdentity?.takeIf { it.channel == channel }?.let { return Plan.Install(it.version) }
        }
        val installer = HarnessNpmInstaller(app)
        val plan = try {
            kotlinx.coroutines.withTimeoutOrNull(50_000) {
                val picked = channel
                val version = installer.resolveVersion(picked)
                if (active?.version == version) {
                    runtime.recordChannel(active, picked)
                    HarnessSettings(app).updateChannel = picked
                    Plan.Ready
                } else Plan.Install(version)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        }
        if (plan != null) return plan
        // 断网或镜像不可用时仍可进入已经安装的运行环境。
        deckInstallLog(app, "plan resolve failed channel=" + channel.tag)
        return if (active != null) Plan.Ready else Plan.Unreachable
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
        const val KEY_DEVICE_SETUP = "deviceSetupDone"
    }
}
