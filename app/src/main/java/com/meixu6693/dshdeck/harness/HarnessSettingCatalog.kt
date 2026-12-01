package com.meixu6693.dshdeck.harness

import android.app.NotificationManager
import android.content.Context
import android.provider.Settings
import androidx.annotation.StringRes
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.cap.phone.PhoneServices
import com.meixu6693.dshdeck.cap.phone.a11y.ScreenAccessibility
import com.meixu6693.dshdeck.i18n.AppLanguage
import com.meixu6693.dshdeck.settings.DarkScreenMode
import com.meixu6693.dshdeck.settings.FeatureFlags
import com.meixu6693.dshdeck.settings.ProviderStore
import com.meixu6693.dshdeck.settings.ThemeAccent
import com.meixu6693.dshdeck.settings.ThemeMode
import com.meixu6693.dshdeck.settings.WorkStepsLevel
import java.util.Locale
import kotlinx.serialization.json.JsonPrimitive

/** 二级列表的分组名;设置首页不渲染这些名字。 */
internal enum class SettingGroup(@StringRes val title: Int) {
    Model(R.string.hsettings_model),
    Phone(R.string.hsettings_phone),
    Workspace(R.string.hsettings_workspace),
    Tools(R.string.hsettings_tools),
    Preferences(R.string.hsettings_preferences),
    Updates(R.string.hsettings_updates),
}

/** 打开后由设置页自己处理的独立页面。 */
internal enum class NativeSetting(val wire: String) {
    Models("models"), Providers("providers"), TestModel("test_model"), Phone("phone"), Shizuku("shizuku"), Apps("apps"), Skills("skills"),
    Storage("storage"), Backup("backup"), Plugins("plugins"), PluginIndex("plugin_index"), Mcp("mcp"),
    Bash("bash"), Notifications("notifications"), AppUpdates("app_updates"), Runtime("runtime"),
    Diagnostics("diagnostics"), Usage("usage"), WebSearch("web_search"), Tuning("tuning"),
    SessionLog("session_log"), Maintenance("maintenance"),
    Memory("memory"), Credentials("credentials"),
}

/** 设置页内的编辑器页面;一个设置只有一个编辑位置。 */
internal enum class SettingEditor(val wire: String) {
    ModelDefault("model_default"),
    PermissionDefault("permission_default"),
    WorkSteps("work_steps"),
}

/** 不需要编辑器的直接动作。 */
internal enum class SettingAction(val wire: String) {
    TestConnection("test_connection"),
    OpenAccessibility("open_accessibility"),
    OpenPhoneSetup("open_phone_setup"),
    OpenShizuku("open_shizuku"),
    OpenVendorPopup("open_vendor_popup"),
    OpenVendorBackgroundPopup("open_vendor_background_popup"),
}

internal enum class SettingEffect(val wire: String, @StringRes val title: Int) {
    Immediate("immediate", R.string.hsettings_immediate),
    NextSession("next_session", R.string.hsettings_next_session),
    AfterExecution("after_execution", R.string.hsettings_after_execution),
}

internal data class SettingState(
    val value: JsonPrimitive? = null,
    val configured: Boolean? = null,
    val revision: Int? = null,
    val effective: JsonPrimitive? = value,
)

internal sealed interface SettingBinding {
    val effect: SettingEffect get() = SettingEffect.Immediate

    data class Native(
        val destination: NativeSetting,
        val read: (Context) -> SettingState = { SettingState() },
        val sensitive: Boolean = false,
    ) : SettingBinding

    data class Status(val read: (Context) -> SettingState) : SettingBinding

    data class Preference(
        val choices: List<String>,
        val read: (Context) -> String,
        val write: (Context, String) -> Unit,
        override val effect: SettingEffect = SettingEffect.Immediate,
    ) : SettingBinding {
        fun accepts(value: JsonPrimitive) = value.isString && value.content in choices
    }

    data class Harness(
        val namespace: String,
        val field: String,
        val choices: List<String>,
        val fallback: (Context) -> String,
        override val effect: SettingEffect = SettingEffect.NextSession,
    ) : SettingBinding

    /**
     * Value and option set both live in the DSH host (today the sandbox policy).
     * The UI reads and writes it through the host RPC instead of a static enum.
     */
    data class Sandbox(
        override val effect: SettingEffect = SettingEffect.NextSession,
    ) : SettingBinding
}

internal data class HarnessSetting(
    val id: String,
    @StringRes val title: Int,
    @StringRes val description: Int,
    val aliases: String,
    val group: SettingGroup,
    val binding: SettingBinding,
    /** 同一分类里相近的项用同一个序号,页面据此放在同一张卡片里。 */
    val section: Int = 0,
    val advanced: Boolean = false,
    val editor: SettingEditor? = null,
    val action: SettingAction? = null,
) {
    fun matches(context: Context, query: String): Boolean {
        val index = listOf(id, context.getString(title), context.getString(description), aliases)
            .joinToString(" ").lowercase(Locale.ROOT)
        return query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).all(index::contains)
    }

    val choices: List<String> get() = when (binding) {
        is SettingBinding.Preference -> binding.choices
        is SettingBinding.Harness -> binding.choices
        else -> emptyList()
    }

    val opensEditor: Boolean
        get() = editor != null || action != null || binding is SettingBinding.Native ||
            binding is SettingBinding.Harness ||
            (binding is SettingBinding.Preference && binding.choices != listOf("false", "true"))
}

internal object HarnessSettingCatalog {
    private val preferenceLock = Any()
    private val preferenceRevisions = mutableMapOf<SettingBinding.Preference, Int>()

    val entries = listOf(
        HarnessSetting("model.current", R.string.hsettings_default_model, R.string.hsettings_model_current_help,
            "default LLM 默认 主模型 model", SettingGroup.Model, SettingBinding.Status { settingModelState(it) },
            section = 0, editor = SettingEditor.ModelDefault),
        HarnessSetting("model.accounts", R.string.hsettings_accounts, R.string.hsettings_accounts_help,
            "provider account API key 服务商 账号 密钥 凭据", SettingGroup.Model,
            SettingBinding.Native(NativeSetting.Providers, { context ->
                SettingState(configured = HarnessSettings(context).provider.configured(ProviderStore.get(context)) != null)
            }, sensitive = true), section = 0),
        HarnessSetting("model.test", R.string.hsettings_test_model, R.string.hsettings_test_model_help,
            "ping test 连通 可用 测试连接", SettingGroup.Model, SettingBinding.Native(NativeSetting.TestModel),
            section = 0, action = SettingAction.TestConnection),
        HarnessSetting("model.credentials", R.string.hsettings_secrets, R.string.hsettings_secrets_help,
            "credentials secret password API key 密钥 凭据 密码", SettingGroup.Model,
            SettingBinding.Native(NativeSetting.Credentials, sensitive = true), section = 0),
        HarnessSetting("tools.memory", R.string.hsettings_memory, R.string.hsettings_memory_help,
            "memory mnemon 记忆 跨会话 自动捕获", SettingGroup.Tools,
            SettingBinding.Native(NativeSetting.Memory), section = 1),

        HarnessSetting("phone.accessibility", R.string.hsettings_a11y, R.string.hsettings_a11y_help,
            "accessibility 无障碍 辅助 服务", SettingGroup.Phone, SettingBinding.Status { accessibilityState(it) },
            section = 0, action = SettingAction.OpenAccessibility),
        HarnessSetting("phone.assistant", R.string.hsettings_phone_assistant, R.string.hsettings_assistant_help,
            "helper 手机助手 连接 无线调试 transport", SettingGroup.Phone,
            SettingBinding.Status {
                val transport = PhoneServices.of(it).shellManager.transport.value
                SettingState(JsonPrimitive(transport.name), configured = true)
            }, section = 0, action = SettingAction.OpenPhoneSetup),
        HarnessSetting("phone.shizuku", R.string.hsettings_shizuku, R.string.hsettings_shizuku_help,
            "Shizuku 授权 无线调试 配对 adb", SettingGroup.Phone, SettingBinding.Status { shizukuState(it) },
            section = 0, action = SettingAction.OpenShizuku),
        HarnessSetting("phone.notifications", R.string.hsettings_notification_alerts, R.string.hsettings_notification_alerts_help,
            "notification 通知 提醒 权限", SettingGroup.Phone,
            SettingBinding.Native(NativeSetting.Notifications, { notificationState(it) }), section = 1),
        HarnessSetting("phone.popup", R.string.hsettings_vendor_popup, R.string.hsettings_vendor_popup_help,
            "HyperOS MIUI 弹出窗口 popup 厂商", SettingGroup.Phone,
            SettingBinding.Status { context ->
                SettingState(JsonPrimitive(if (HarnessVendorPermissions.overlayAllowed(context)) "allowed" else "denied"))
            }, section = 1, action = SettingAction.OpenVendorPopup),
        HarnessSetting("phone.background_popup", R.string.hsettings_vendor_background_popup, R.string.hsettings_vendor_background_popup_help,
            "HyperOS MIUI 后台弹出界面 background popup 厂商", SettingGroup.Phone,
            SettingBinding.Status { context ->
                val value = when (HarnessVendorPermissions.backgroundStartAllowed(context)) {
                    true -> "allowed"
                    false -> "denied"
                    null -> "unavailable"
                }
                SettingState(JsonPrimitive(value))
            }, section = 1, action = SettingAction.OpenVendorBackgroundPopup),
        HarnessSetting("phone.apps", R.string.hsettings_app_access, R.string.hsettings_app_access_help,
            "allowlist 应用授权 白名单 apps", SettingGroup.Phone, SettingBinding.Native(NativeSetting.Apps), section = 2),
        HarnessSetting("phone.keep_awake", R.string.hsettings_keep_awake, R.string.hsettings_keep_awake_help,
            "wakelock awake 常亮 锁屏", SettingGroup.Phone,
            booleanPreference({ FeatureFlags.get(it).keepScreenOn() }, { context, value -> FeatureFlags.get(context).setKeepScreenOn(value) }),
            section = 3),
        HarnessSetting("phone.dark_screen", R.string.settings_dark_screen, R.string.settings_dark_screen_sub,
            "dark screen volume key 熄屏 音量键", SettingGroup.Phone,
            booleanPreference({ FeatureFlags.get(it).volumeKeyDarkScreen() }, { context, value -> FeatureFlags.get(context).setVolumeKeyDarkScreen(value) }),
            section = 3),
        HarnessSetting("phone.dark_screen_mode", R.string.dark_screen_mode, R.string.dark_screen_mode_help,
            "screen off transparent overlay 熄屏 透明遮罩", SettingGroup.Phone,
            enumPreference(DarkScreenMode.entries, { FeatureFlags.get(it).darkScreenMode() },
                { context, value -> FeatureFlags.get(context).setDarkScreenMode(value) }), section = 3),
        HarnessSetting("phone.mute", R.string.hsettings_mute, R.string.hsettings_mute_help,
            "mute sound 音量 静音", SettingGroup.Phone,
            booleanPreference({ FeatureFlags.get(it).muteTarget() }, { context, value -> FeatureFlags.get(context).setMuteTarget(value) }),
            section = 3),

        HarnessSetting("workspace.files", R.string.hsettings_default_permission, R.string.hsettings_workspace_files_help,
            "permission scope readonly 默认权限 工作区 文件权限", SettingGroup.Workspace,
            SettingBinding.Sandbox(),
            section = 0, editor = SettingEditor.PermissionDefault),
        HarnessSetting("workspace.skills", R.string.hsettings_global_skills, R.string.hsettings_global_skills_help,
            "Skills import 技能 导入 全局", SettingGroup.Workspace, SettingBinding.Native(NativeSetting.Skills), section = 0),
        HarnessSetting("workspace.storage", R.string.hsettings_storage, R.string.hsettings_storage_help,
            "disk space GB 磁盘 用量 存储", SettingGroup.Workspace, SettingBinding.Native(NativeSetting.Storage), section = 1),
        HarnessSetting("workspace.backup", R.string.hsettings_backup, R.string.hsettings_backup_help,
            "export import restore 备份 恢复", SettingGroup.Workspace, SettingBinding.Native(NativeSetting.Backup), section = 1),

        HarnessSetting("tools.plugins", R.string.hsettings_plugins, R.string.hsettings_plugins_help,
            "DSH plugin 插件 安装 启停 卸载", SettingGroup.Tools,
            SettingBinding.Native(NativeSetting.Plugins, { context ->
                SettingState(configured = HarnessSdkSessionHost.get(context).liveStatus().settingsReady)
            }, sensitive = true), section = 0),
        HarnessSetting("tools.plugin_index", R.string.hsettings_plugin_index, R.string.hsettings_plugin_index_help,
            "market index 插件索引 市场 来源 URL", SettingGroup.Tools, SettingBinding.Native(NativeSetting.PluginIndex), section = 0),
        HarnessSetting("tools.mcp", R.string.hsettings_mcp, R.string.hsettings_mcp_help,
            "MCP server connector 连接 MCP", SettingGroup.Tools, SettingBinding.Native(NativeSetting.Mcp), section = 1),
        HarnessSetting("tools.bash", R.string.hsettings_bash, R.string.hsettings_bash_help,
            "shell abwrap sandbox 终端 沙箱 超时 输出上限", SettingGroup.Tools,
            SettingBinding.Native(NativeSetting.Bash, { context ->
                val status = HarnessSdkSessionHost.get(context).liveStatus().bash
                val value = when {
                    status == null -> "not_checked"
                    status.ready -> "ready"
                    else -> "unavailable"
                }
                SettingState(JsonPrimitive(value), configured = status?.ready == true)
            }), section = 1),
        HarnessSetting("tools.web_search", R.string.hsettings_web_search, R.string.hsettings_web_search_help,
            "web search 网页搜索 来源 搜索", SettingGroup.Tools,
            SettingBinding.Native(NativeSetting.WebSearch), section = 1),
        HarnessSetting("tools.tuning", R.string.hsettings_tuning, R.string.hsettings_tuning_help,
            "terminal agent loop subagent 终端 循环 子智能体 调参", SettingGroup.Tools,
            SettingBinding.Native(NativeSetting.Tuning), section = 2, advanced = true),

        HarnessSetting("preferences.steps", R.string.hsettings_work_steps, R.string.hsettings_work_steps_help,
            "steps display 工作步骤 展示 详细 简洁", SettingGroup.Preferences,
            SettingBinding.Preference(WorkStepsLevel.entries.map { it.name }, { FeatureFlags.get(it).workStepsLevel().name },
                { context, value -> FeatureFlags.get(context).setWorkStepsLevel(WorkStepsLevel.valueOf(value)) }),
            section = 0, editor = SettingEditor.WorkSteps),
        HarnessSetting("preferences.usage", R.string.hsettings_usage, R.string.hsettings_usage_help,
            "performance usage token 性能 用量 统计", SettingGroup.Preferences, SettingBinding.Native(NativeSetting.Usage), section = 0),
        HarnessSetting("preferences.language", R.string.hsettings_language, R.string.hsettings_language_help,
            "locale 中文 English 语言", SettingGroup.Preferences,
            enumPreference(AppLanguage.entries, AppLanguage::current, { context, value -> AppLanguage.set(context, value) }), section = 1),
        HarnessSetting("preferences.appearance", R.string.hsettings_appearance, R.string.hsettings_appearance_help,
            "theme dark light 深色 浅色 主题 外观", SettingGroup.Preferences,
            enumPreference(ThemeMode.entries, { FeatureFlags.get(it).themeMode() },
                { context, value -> FeatureFlags.get(context).setThemeMode(value) }), section = 1),
        HarnessSetting("preferences.accent", R.string.hsettings_accent, R.string.hsettings_accent_help,
            "accent color 强调色", SettingGroup.Preferences,
            enumPreference(ThemeAccent.entries, { FeatureFlags.get(it).themeAccent() },
                { context, value -> FeatureFlags.get(context).setThemeAccent(value) }), section = 1),
        HarnessSetting("preferences.notifications", R.string.hsettings_notifications, R.string.hsettings_notifications_help,
            "notification permission alerts task 通知 提醒", SettingGroup.Preferences,
            SettingBinding.Native(NativeSetting.Notifications, { notificationState(it) }), section = 2),
        HarnessSetting("preferences.dnd", R.string.hsettings_schedule_dnd, R.string.hsettings_schedule_dnd_help,
            "quiet hours DND 免打扰 定时任务", SettingGroup.Preferences,
            booleanPreference({ FeatureFlags.get(it).scheduledQuietHours().enabled },
                { context, value ->
                    val flags = FeatureFlags.get(context)
                    flags.setScheduledQuietHours(flags.scheduledQuietHours().copy(enabled = value))
                }), section = 2),
        HarnessSetting("preferences.resident", R.string.harness_schedule_resident, R.string.harness_schedule_resident_summary,
            "daemon background schedule 常驻 定时 后台", SettingGroup.Preferences,
            booleanPreference({ HarnessSettings(it).keepResident }, { context, value ->
                HarnessSettings(context).keepResident = value
                HarnessWakeService.start(context)
            }), section = 2),
        HarnessSetting("preferences.session_log", R.string.hsettings_session_log, R.string.hsettings_session_log_help,
            "session log upload 会话日志 上传", SettingGroup.Preferences,
            SettingBinding.Native(NativeSetting.SessionLog), section = 2),
        HarnessSetting("preferences.steps_auto_collapse", R.string.hsettings_steps_auto_collapse,
            R.string.hsettings_steps_auto_collapse_help, "collapse 自动收起 工作步骤", SettingGroup.Preferences,
            booleanPreference({ FeatureFlags.get(it).workStepsAutoCollapse() },
                { context, value -> FeatureFlags.get(context).setWorkStepsAutoCollapse(value) }), section = 3, advanced = true),
        HarnessSetting("preferences.steps_collapse_reply", R.string.hsettings_steps_collapse_reply,
            R.string.hsettings_steps_collapse_reply_help, "collapse reply 收起 回复", SettingGroup.Preferences,
            booleanPreference({ FeatureFlags.get(it).workStepsCollapsedReply() },
                { context, value -> FeatureFlags.get(context).setWorkStepsCollapsedReply(value) }), section = 3, advanced = true),

        HarnessSetting("updates.app", R.string.harness_app_updates, R.string.hsettings_app_updates_help,
            "APK version 应用更新 版本", SettingGroup.Updates,
            SettingBinding.Native(NativeSetting.AppUpdates, {
                SettingState(JsonPrimitive(com.meixu6693.dshdeck.BuildConfig.VERSION_NAME))
            }), section = 0),
        HarnessSetting("updates.harness", R.string.harness_runtime_updates, R.string.hsettings_runtime_updates_help,
            "DSH version 运行时 Harness 更新", SettingGroup.Updates,
            SettingBinding.Native(NativeSetting.Runtime, {
                SettingState(HarnessRuntime(it).activeIdentity?.version?.let(::JsonPrimitive))
            }), section = 0),
        HarnessSetting("updates.channel", R.string.hsettings_update_channel, R.string.hsettings_update_channel_help,
            "latest alpha stable release 通道 更新", SettingGroup.Updates,
            SettingBinding.Preference(HarnessChannel.entries.map { it.tag },
                { HarnessSettings(it).updateChannel.tag },
                { context, value -> HarnessSettings(context).updateChannel = HarnessChannel.entries.first { it.tag == value } }),
            section = 0),
        HarnessSetting("updates.diagnostics", R.string.hsettings_diagnostics, R.string.hsettings_diagnostics_help,
            "host runtime status 宿主 诊断 自检", SettingGroup.Updates,
            SettingBinding.Native(NativeSetting.Diagnostics), section = 0),
        HarnessSetting("updates.maintenance", R.string.hsettings_runtime_maintenance, R.string.hsettings_runtime_maintenance_help,
            "manual import rollback 运行时维护 导入 回滚", SettingGroup.Updates,
            SettingBinding.Native(NativeSetting.Maintenance), section = 1),
    ).also { require(it.distinctBy(HarnessSetting::id).size == it.size) }

    /** 首页顺序:五组、组名不渲染。每项是设置行或分类入口。 */
    val home: List<List<Any>> = listOf(
        listOf("model.current", "model.accounts", "model.credentials"),
        listOf(SettingGroup.Phone),
        listOf("workspace.files", SettingGroup.Workspace, SettingGroup.Tools, "tools.memory"),
        listOf(SettingGroup.Preferences),
        listOf(SettingGroup.Updates),
    )

    private fun settingModelState(context: Context): SettingState {
        val store = ProviderStore.get(context)
        val provider = HarnessSettings(context).provider.configured(store)
        val model = provider?.selectedModel(store)
        return SettingState(model?.let(::JsonPrimitive), configured = model != null)
    }

    private fun accessibilityState(context: Context): SettingState {
        val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty()
            .split(':')
            .any { it.equals("${context.packageName}/com.meixu6693.dshdeck.a11y.DeckAccessibilityService", true) ||
                it.equals("${context.packageName}/.a11y.DeckAccessibilityService", true) }
        val running = ScreenAccessibility.instance.value != null
        val value = when {
            running -> "on"
            enabled -> "enabled_not_running"
            else -> "off"
        }
        return SettingState(JsonPrimitive(value), configured = running)
    }

    private fun shizukuState(context: Context): SettingState {
        val state = PhoneServices.of(context).shellManager.shizuku.state.value
        val value = when {
            !state.installed -> "not_installed"
            !state.running -> "not_running"
            !state.permissionGranted -> "permission_needed"
            else -> "ready"
        }
        return SettingState(JsonPrimitive(value), configured = state.ready)
    }

    private fun notificationState(context: Context): SettingState {
        val enabled = context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        return SettingState(JsonPrimitive(enabled.toString()), configured = enabled)
    }

    private fun booleanPreference(read: (Context) -> Boolean, write: (Context, Boolean) -> Unit) =
        SettingBinding.Preference(listOf("false", "true"), { read(it).toString() },
            { context, value -> write(context, value.toBooleanStrict()) })

    private fun <E : Enum<E>> enumPreference(
        values: List<E>,
        read: (Context) -> E,
        write: (Context, E) -> Unit,
        effect: SettingEffect = SettingEffect.Immediate,
    ) = SettingBinding.Preference(values.map { it.name }, { read(it).name }, { context, value ->
        write(context, values.first { it.name == value })
    }, effect)

    fun readLocal(context: Context, binding: SettingBinding): SettingState = synchronized(preferenceLock) {
        when (binding) {
            is SettingBinding.Native -> binding.read(context).let {
                if (binding.sensitive) SettingState(configured = it.configured == true) else it
            }
            is SettingBinding.Status -> binding.read(context)
            is SettingBinding.Preference -> SettingState(
                JsonPrimitive(binding.read(context)), revision = preferenceRevisions.getOrDefault(binding, 0),
            )
            is SettingBinding.Harness -> SettingState(JsonPrimitive(binding.fallback(context)), effective = null)
            is SettingBinding.Sandbox -> SettingState()
        }
    }

    fun writeLocal(context: Context, binding: SettingBinding.Preference, expected: SettingState, value: JsonPrimitive): Boolean =
        synchronized(preferenceLock) {
            require(binding.accepts(value))
            if (readLocal(context, binding) != expected) return@synchronized false
            binding.write(context, value.content)
            preferenceRevisions[binding] = checkNotNull(expected.revision) + 1
            true
        }
}
