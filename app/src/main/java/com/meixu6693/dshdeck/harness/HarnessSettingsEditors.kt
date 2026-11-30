package com.meixu6693.dshdeck.harness

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.core.model.ModelRole
import com.meixu6693.dshdeck.settings.ProviderStore
import com.meixu6693.dshdeck.settings.RoleChoice
import com.meixu6693.dshdeck.settings.WorkStepsLevel
import com.meixu6693.dshdeck.settings.choose
import com.meixu6693.dshdeck.settings.mainReasoningLevels
import com.meixu6693.dshdeck.settings.setReasoningEffort
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckType
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.intOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.meixu6693.dshdeck.ui.components.GroupCard
import com.meixu6693.dshdeck.ui.components.ListRow
import com.meixu6693.dshdeck.ui.components.DeckDialog
import com.meixu6693.dshdeck.ui.components.PageScaffold
import com.meixu6693.dshdeck.ui.components.RadioRow
import com.meixu6693.dshdeck.ui.components.RowChevron
import com.meixu6693.dshdeck.ui.components.RowValue
import com.meixu6693.dshdeck.ui.theme.DeckIcons

/** 默认模型编辑器:选模型、按模型声明的档位选推理强度。 */
@Composable
internal fun ModelDefaultEditor(
    store: ProviderStore,
    onBack: () -> Unit,
    onOpenAccounts: () -> Unit,
) {
    val configs by store.configs.collectAsState()
    val roles by store.roles.collectAsState()
    val providers by store.providers.collectAsState()
    val chatConfigs = configs.filter { it.model.isNotBlank() }
    val currentId = roles.main
    val appContext = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    // DSH reads its own agent-default-model; keep it in step with the model picked here.
    fun syncDsh(provider: String?, model: String?, effort: String?, clearEffort: Boolean) {
        if (provider == null || model == null) return
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    withHarnessHost(appContext) { control ->
                        suspend fun revision(field: String): Int? = (control.readSetting("agent-default-model", field)["revision"] as? kotlinx.serialization.json.JsonPrimitive)?.intOrNull
                        revision("provider")?.let { control.writeSetting("agent-default-model", "provider", kotlinx.serialization.json.JsonPrimitive(provider), it) }
                        revision("model")?.let { control.writeSetting("agent-default-model", "model", kotlinx.serialization.json.JsonPrimitive(model), it) }
                        when {
                            clearEffort -> control.writeSettingPath("agent-default-model", listOf("reasoningEffort"), kotlinx.serialization.json.JsonNull, null)
                            effort != null -> revision("reasoningEffort")?.let { control.writeSetting("agent-default-model", "reasoningEffort", kotlinx.serialization.json.JsonPrimitive(effort), it) }
                        }
                        true
                    }
                }
            }
        }
    }
    fun routeOf(providerId: String): String? = HarnessProvider.entries.firstOrNull { it != HarnessProvider.Auto && it.providerId(store) == providerId }?.route
    val currentConfig = chatConfigs.firstOrNull { it.id == currentId }
    val currentModel = currentConfig?.model
    val currentRoute = currentConfig?.let { routeOf(it.providerId) }
    val effort = roles.reasoningEffort(ModelRole.Main)
    PageScaffold(stringResource(R.string.hsettings_model_editor), onBack) {
        GroupCard {
            chatConfigs.forEachIndexed { i, config ->
                val provider = providers.firstOrNull { it.id == config.providerId }
                val label = listOfNotNull(provider?.name, config.model).joinToString(" · ")
                RadioRow(
                    title = label, selected = currentId == config.id,
                    onClick = {
                        store.choose(ModelRole.Main, RoleChoice.Model(config.id))
                        syncDsh(routeOf(config.providerId), config.model, effort, clearEffort = false)
                    },
                    first = i == 0, modifier = Modifier.testTag("model-choice-${config.id}"),
                )
            }
            if (chatConfigs.isEmpty()) {
                ListRow(DeckIcons.Spark, stringResource(R.string.hsettings_accounts), first = true,
                    modifier = Modifier.testTag("model-open-accounts"), onClick = onOpenAccounts) { RowChevron() }
            }
        }
        val levels = store.mainReasoningLevels()
        GroupCard {
            if (levels.isEmpty()) {
                ListRow(DeckIcons.Spark, stringResource(R.string.hsettings_reasoning), first = true) {
                    RowValue(stringResource(R.string.hsettings_reasoning_none))
                }
            } else {
                ListRow(DeckIcons.Spark, stringResource(R.string.hsettings_reasoning), first = true) {
                    RowValue(effort ?: stringResource(R.string.hsettings_reasoning_default))
                }
                levels.forEach { level ->
                    RadioRow(
                        title = level, selected = effort == level,
                        onClick = {
                            store.setReasoningEffort(ModelRole.Main, level)
                            syncDsh(currentRoute, currentModel, level, clearEffort = false)
                        },
                        first = false, modifier = Modifier.testTag("reasoning-$level"),
                    )
                }
                RadioRow(
                    title = stringResource(R.string.hsettings_reasoning_default), selected = effort == null,
                    onClick = {
                        store.setReasoningEffort(ModelRole.Main, null)
                        syncDsh(currentRoute, currentModel, null, clearEffort = true)
                    },
                    first = false, modifier = Modifier.testTag("reasoning-default"),
                )
            }
        }
        GroupCard {
            ListRow(DeckIcons.Link, stringResource(R.string.hsettings_accounts), first = true,
                modifier = Modifier.testTag("model-default-accounts"), onClick = onOpenAccounts) { RowChevron() }
        }
    }
}

/**
 * 默认权限编辑器:选项来自宿主 sandbox-policy 报的模式目录;宿主说不可用的项
 * 只展示原因,不在这里判断。写成功后把本地启动缓存改成读回值。
 */
@Composable
internal fun PermissionDefaultEditor(onBack: () -> Unit) {
    val appContext = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<SandboxModeState?>(null) }
    var busy by remember { mutableStateOf(true) }
    var failure by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        busy = true
        failure = null
        try {
            state = withContext(Dispatchers.IO) {
                withHarnessHost(appContext) { HarnessProviderCatalog.defaultSandboxMode(it) }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // 读不到就按"暂时连不上宿主"讲,不猜具体值。
            state = null
        } finally {
            busy = false
        }
    }
    fun write(mode: String) {
        if (busy || state == null) return
        scope.launch {
            busy = true
            failure = null
            try {
                val next = withContext(Dispatchers.IO) {
                    withHarnessHost(appContext) {
                        HarnessProviderCatalog.setDefaultSandboxMode(it, mode)
                    }
                } ?: run {
                    failure = appContext.getString(R.string.hsettings_permission_host_offline)
                    return@launch
                }
                state = next
                if (!next.saved) {
                    failure = next.mode
                    return@launch
                }
                // 运行时启动时仍读本地缓存,写成功后跟着改成读回的值。
                HarnessSettings(appContext).permissionMode = next.mode
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                failure = (error as? HarnessControlException)?.code ?: error.message
            } finally {
                busy = false
            }
        }
    }
    val options = state?.modes.orEmpty()
    PageScaffold(stringResource(R.string.hsettings_permission_editor), onBack) {
        GroupCard {
            options.forEachIndexed { i, option ->
                RadioRow(
                    title = permissionModeLabel(option.id),
                    selected = state?.mode == option.id,
                    onClick = { if (!busy && option.available) write(option.id) },
                    first = i == 0,
                    enabled = !busy && option.available,
                    subtitle = permissionModeReason(option.reason),
                    modifier = Modifier.testTag("permission-${option.id.replace('-', '_')}"),
                )
            }
            if (options.isEmpty()) {
                RadioRow(
                    title = permissionModeLabel(state?.mode),
                    selected = true,
                    onClick = {},
                    first = true,
                    enabled = false,
                    subtitle = if (state == null) null else stringResource(R.string.hsettings_permission_modes_missing),
                    modifier = Modifier.testTag("permission-current"),
                )
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
            val note = when {
                busy -> null
                failure != null -> stringResource(R.string.hsettings_permission_write_failed, failure.orEmpty())
                state == null -> stringResource(R.string.hsettings_permission_host_offline)
                else -> stringResource(R.string.hsettings_permission_default_readback, permissionModeLabel(state?.mode))
            }
            if (note != null) {
                Text(
                    note, style = DeckType.Caption,
                    color = if (failure != null) DeckTheme.colors.warn else DeckTheme.colors.ink3,
                )
            }
        }
    }
}

/** 「只读 / 工作区写 / 完全权限 / 自动审查」的显示名;未知模式原样显示 id。 */
@Composable
internal fun permissionModeLabel(mode: String?): String = when {
    mode.isNullOrEmpty() -> stringResource(R.string.hsettings_unavailable)
    mode == "read-only" -> stringResource(R.string.hsettings_preset_readonly)
    mode == "workspace-write" -> stringResource(R.string.hsettings_preset_workspace)
    mode == "danger-full-access" -> stringResource(R.string.hsettings_preset_full)
    mode == "auto-review" -> stringResource(R.string.hsettings_preset_auto_review)
    else -> mode.orEmpty()
}

/** 宿主返回的 reason code → 本地化说明;未知 code 原样显示。 */
@Composable
internal fun permissionModeReason(reason: String?): String? = when {
    reason.isNullOrEmpty() -> null
    reason == "no_unconfined_channel" -> stringResource(R.string.hsettings_preset_full_unavailable)
    reason == "verification_required" -> stringResource(R.string.hsettings_mode_reason_verification_required)
    else -> stringResource(R.string.hsettings_mode_reason_unknown, reason.orEmpty())
}

/** 工作步骤展示四档。 */
@Composable
internal fun WorkStepsEditor(
    current: WorkStepsLevel,
    onSelect: (WorkStepsLevel) -> Unit,
    onBack: () -> Unit,
) {
    PageScaffold(stringResource(R.string.hsettings_steps_editor), onBack) {
        GroupCard {
            WorkStepsLevel.entries.forEachIndexed { i, level ->
                RadioRow(
                    title = stringResource(level.label()), selected = current == level,
                    onClick = { onSelect(level) }, first = i == 0,
                    modifier = Modifier.testTag("steps-${level.name.lowercase()}"),
                )
            }
        }
    }
}

internal fun WorkStepsLevel.label(): Int = when (this) {
    WorkStepsLevel.Concise -> R.string.hsettings_step_concise
    WorkStepsLevel.Standard -> R.string.hsettings_step_standard
    WorkStepsLevel.Detailed -> R.string.hsettings_step_detailed
    WorkStepsLevel.Full -> R.string.hsettings_step_full
}

/** 语言/外观/强调色/通道这类少量固定选项的选择器。 */
@Composable
internal fun ChoiceEditor(
    title: String,
    choices: List<Pair<String, String>>,
    current: String?,
    onSelect: (String) -> Unit,
    onBack: () -> Unit,
) {
    PageScaffold(title, onBack) {
        GroupCard {
            choices.forEachIndexed { i, (value, label) ->
                RadioRow(
                    title = label, selected = current == value,
                    onClick = { onSelect(value) }, first = i == 0,
                    modifier = Modifier.fillMaxWidth().testTag("choice-$value"),
                )
            }
        }
    }
}
