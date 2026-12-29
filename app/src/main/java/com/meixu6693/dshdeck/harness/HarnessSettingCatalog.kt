package com.meixu6693.dshdeck.harness

import android.app.NotificationManager
import android.content.Context
import android.provider.Settings
import androidx.annotation.StringRes
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.cap.phone.PhoneServices
import com.meixu6693.dshdeck.cap.phone.a11y.ScreenAccessibility
import com.meixu6693.dshdeck.i18n.AppLanguage
import com.meixu6693.dshdeck.settings.FeatureFlags
import com.meixu6693.dshdeck.settings.ThemeAccent
import com.meixu6693.dshdeck.settings.ThemeMode
import java.util.Locale
import kotlinx.serialization.json.JsonPrimitive

/** Search categories and confirmation scope for the DSH settings tools. */
internal enum class SettingGroup(@StringRes val title: Int) {
    Model(R.string.hsettings_model),
    Phone(R.string.hsettings_phone),
    Workspace(R.string.hsettings_workspace),
    Tools(R.string.hsettings_tools),
    Preferences(R.string.hsettings_preferences),
    Updates(R.string.hsettings_updates),
}

internal enum class SettingEffect(val wire: String, @StringRes val title: Int) {
    Immediate("immediate", R.string.hsettings_immediate),
    NextSession("next_session", R.string.hsettings_next_session),
}

internal data class SettingState(
    val value: JsonPrimitive? = null,
    val configured: Boolean? = null,
    val revision: Int? = null,
    val options: List<String> = emptyList(),
    val selection: SdkModelSelection? = null,
)

internal sealed interface SettingBinding {
    val effect: SettingEffect get() = SettingEffect.Immediate

    data object DefaultModel : SettingBinding
    data object Providers : SettingBinding

    data class Status(val read: (Context) -> SettingState) : SettingBinding

    data class Preference(
        val choices: List<String>,
        val read: (Context) -> String,
        val write: (Context, String) -> Unit,
        override val effect: SettingEffect = SettingEffect.Immediate,
    ) : SettingBinding {
        fun accepts(value: JsonPrimitive) = value.isString && value.content in choices
    }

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
) {
    fun matches(context: Context, query: String): Boolean {
        val index = listOf(id, context.getString(title), context.getString(description), aliases)
            .joinToString(" ").lowercase(Locale.ROOT)
        return query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).all(index::contains)
    }

    val writable: Boolean get() = binding is SettingBinding.Preference || binding is SettingBinding.Sandbox

    val choices: List<String> get() = when (binding) {
        is SettingBinding.Preference -> binding.choices
        else -> emptyList()
    }
}

internal object HarnessSettingCatalog {
    private val preferenceLock = Any()
    private val preferenceRevisions = mutableMapOf<SettingBinding.Preference, Int>()

    val entries = listOf(
        HarnessSetting("model.current", R.string.hsettings_default_model, R.string.hsettings_model_current_help,
            "default LLM 默认模型 model", SettingGroup.Model, SettingBinding.DefaultModel),
        HarnessSetting("model.accounts", R.string.hsettings_accounts, R.string.hsettings_accounts_help,
            "provider account API key 服务商 账号 密钥 凭据", SettingGroup.Model,
            SettingBinding.Providers),

        HarnessSetting("phone.accessibility", R.string.hsettings_a11y, R.string.hsettings_a11y_help,
            "accessibility 无障碍 辅助 服务", SettingGroup.Phone, SettingBinding.Status { accessibilityState(it) }),
        HarnessSetting("phone.assistant", R.string.hsettings_phone_assistant, R.string.hsettings_assistant_help,
            "helper 手机控制 连接", SettingGroup.Phone,
            SettingBinding.Status { context ->
                val phone = PhoneServices.of(context)
                val available = ScreenAccessibility.instance.value != null &&
                    phone.hub.shell.value?.asBinder()?.isBinderAlive == true
                SettingState(JsonPrimitive(when {
                    available -> "ready"
                    else -> "setup_required"
                }), configured = available)
            }),
        HarnessSetting("phone.notifications", R.string.hsettings_notification_alerts, R.string.hsettings_notification_alerts_help,
            "notification 通知 提醒 权限", SettingGroup.Phone,
            SettingBinding.Status { notificationState(it) }),
        HarnessSetting("phone.popup", R.string.hsettings_vendor_popup, R.string.hsettings_vendor_popup_help,
            "HyperOS MIUI 弹出窗口 popup 厂商", SettingGroup.Phone,
            SettingBinding.Status { context ->
                SettingState(JsonPrimitive(if (HarnessVendorPermissions.overlayAllowed(context)) "allowed" else "denied"))
            }),
        HarnessSetting("phone.background_popup", R.string.hsettings_vendor_background_popup, R.string.hsettings_vendor_background_popup_help,
            "HyperOS MIUI 后台弹出界面 background popup 厂商", SettingGroup.Phone,
            SettingBinding.Status { context ->
                val value = when (HarnessVendorPermissions.backgroundStartAllowed(context)) {
                    true -> "allowed"
                    false -> "denied"
                    null -> "unavailable"
                }
                SettingState(JsonPrimitive(value))
            }),
        HarnessSetting("phone.keep_awake", R.string.hsettings_keep_awake, R.string.hsettings_keep_awake_help,
            "wakelock awake 常亮 锁屏", SettingGroup.Phone,
            booleanPreference({ FeatureFlags.get(it).keepScreenOn() }, { context, value -> FeatureFlags.get(context).setKeepScreenOn(value) })),
        HarnessSetting("phone.dark_screen", R.string.settings_dark_screen, R.string.settings_dark_screen_sub,
            "dark screen volume key 熄屏 音量键", SettingGroup.Phone,
            booleanPreference({ FeatureFlags.get(it).volumeKeyDarkScreen() }, { context, value -> FeatureFlags.get(context).setVolumeKeyDarkScreen(value) })),
        HarnessSetting("phone.mute", R.string.hsettings_mute, R.string.hsettings_mute_help,
            "mute sound 音量 静音", SettingGroup.Phone,
            booleanPreference({ FeatureFlags.get(it).muteTarget() }, { context, value -> FeatureFlags.get(context).setMuteTarget(value) })),

        HarnessSetting("workspace.files", R.string.hsettings_default_permission, R.string.hsettings_workspace_files_help,
            "permission scope readonly 默认权限 工作区 文件权限", SettingGroup.Workspace,
            SettingBinding.Sandbox()),
        HarnessSetting("tools.bash", R.string.hsettings_bash, R.string.hsettings_bash_help,
            "shell sandbox 终端 沙箱", SettingGroup.Tools,
            SettingBinding.Status { context ->
                val status = HarnessSdkSessionHost.get(context).bashReady()
                val value = when {
                    status == null -> "not_checked"
                    status -> "ready"
                    else -> "unavailable"
                }
                SettingState(JsonPrimitive(value), configured = status == true)
            }),
        HarnessSetting("preferences.language", R.string.hsettings_language, R.string.hsettings_language_help,
            "locale 中文 English 语言", SettingGroup.Preferences,
            enumPreference(AppLanguage.entries, AppLanguage::current, { context, value -> AppLanguage.set(context, value) })),
        HarnessSetting("preferences.appearance", R.string.hsettings_appearance, R.string.hsettings_appearance_help,
            "theme dark light 深色 浅色 主题 外观", SettingGroup.Preferences,
            enumPreference(ThemeMode.entries, { FeatureFlags.get(it).themeMode() },
                { context, value -> FeatureFlags.get(context).setThemeMode(value) })),
        HarnessSetting("preferences.accent", R.string.hsettings_accent, R.string.hsettings_accent_help,
            "accent color 强调色", SettingGroup.Preferences,
            enumPreference(ThemeAccent.entries, { FeatureFlags.get(it).themeAccent() },
                { context, value -> FeatureFlags.get(context).setThemeAccent(value) })),
        HarnessSetting("preferences.dnd", R.string.hsettings_schedule_dnd, R.string.hsettings_schedule_dnd_help,
            "quiet hours DND 免打扰 定时任务", SettingGroup.Preferences,
            booleanPreference({ FeatureFlags.get(it).scheduledQuietHours().enabled },
                { context, value ->
                    val flags = FeatureFlags.get(context)
                    flags.setScheduledQuietHours(flags.scheduledQuietHours().copy(enabled = value))
                })),
        HarnessSetting("preferences.resident", R.string.harness_schedule_resident, R.string.harness_schedule_resident_summary,
            "daemon background schedule 常驻 定时 后台", SettingGroup.Preferences,
            booleanPreference({ HarnessSettings(it).keepResident }, { context, value ->
                HarnessSettings(context).keepResident = value
                HarnessWakeService.start(context)
            })),
        HarnessSetting("updates.app", R.string.harness_app_updates, R.string.hsettings_app_updates_help,
            "APK version 应用更新 版本", SettingGroup.Updates,
            SettingBinding.Status {
                SettingState(JsonPrimitive(com.meixu6693.dshdeck.BuildConfig.VERSION_NAME))
            })),
        HarnessSetting("updates.harness", R.string.harness_runtime_updates, R.string.hsettings_runtime_updates_help,
            "DSH version 运行时 Harness 更新", SettingGroup.Updates,
            SettingBinding.Status {
                val version = HarnessRuntime(it).activeIdentity?.version
                SettingState(version?.let(::JsonPrimitive), configured = version != null)
            }),
        HarnessSetting("updates.channel", R.string.hsettings_update_channel, R.string.hsettings_update_channel_help,
            "latest alpha stable release 通道 更新", SettingGroup.Updates,
            SettingBinding.Preference(HarnessChannel.entries.map { it.tag },
                { HarnessSettings(it).updateChannel.tag },
                { context, value -> HarnessSettings(context).updateChannel = HarnessChannel.entries.first { it.tag == value } })),
    ).also { require(it.distinctBy(HarnessSetting::id).size == it.size) }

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
            is SettingBinding.Status -> binding.read(context)
            is SettingBinding.Preference -> SettingState(
                JsonPrimitive(binding.read(context)), revision = preferenceRevisions.getOrDefault(binding, 0),
            )
            SettingBinding.DefaultModel, SettingBinding.Providers, is SettingBinding.Sandbox -> error("Host setting")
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
