package com.meixu6693.dshdeck.harness

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.backup.ui.BackupScreen
import com.meixu6693.dshdeck.cap.phone.PhoneServices
import com.meixu6693.dshdeck.i18n.AppLanguage
import com.meixu6693.dshdeck.mcp.ui.McpServersScreen
import com.meixu6693.dshdeck.plugin.PluginRegistry
import com.meixu6693.dshdeck.plugin.ui.PluginsScreen
import com.meixu6693.dshdeck.settings.FeatureFlags
import com.meixu6693.dshdeck.settings.Prerequisites
import com.meixu6693.dshdeck.settings.ProviderStore
import com.meixu6693.dshdeck.settings.SystemStatus
import com.meixu6693.dshdeck.settings.ThemeAccent
import com.meixu6693.dshdeck.settings.WorkStepsLevel
import com.meixu6693.dshdeck.core.model.usage.UsageLedger
import com.meixu6693.dshdeck.settings.ui.*
import com.meixu6693.dshdeck.ui.components.*
import com.meixu6693.dshdeck.ui.openInBrowser
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HarnessProductSettings(
    store: ProviderStore,
    status: SystemStatus,
    androidRelease: String,
    onFix: (Fix) -> Unit,
    onBack: () -> Unit,
    onOpenModels: () -> Unit,
    onOpenScreens: () -> Unit,
    onOpenSkills: () -> Unit,
    onOpenAbout: () -> Unit,
    updateAvailable: Boolean,
    openPhoneOps: Boolean,
    onPhoneOpsOpened: () -> Unit,
    openUpdates: Boolean,
    autonomous: Boolean,
    onAutonomous: (Boolean) -> Unit,
    pluginRegistry: PluginRegistry? = null,
    usage: UsageLedger? = null,
    mcpStore: com.meixu6693.dshdeck.settings.McpServerStore? = null,
) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val host = remember(appContext) { HarnessSdkSessionHost.get(appContext) }
    val activeProvider by host.activeProviderPreference.collectAsState()
    val providers by store.providers.collectAsState()
    val configs by store.configs.collectAsState()
    val roles by store.roles.collectAsState()
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val check = Prerequisites.check(status, hasMainModel = roles.hasMain)
    val service = remember(host) { host.settings { error("Use the active Harness control session") } }
    var query by rememberSaveable { mutableStateOf("") }
    var group by rememberSaveable { mutableStateOf(if (openUpdates) SettingGroup.Updates else null) }
    var destination by rememberSaveable { mutableStateOf(if (openUpdates) NativeSetting.Runtime else null) }
    var editor by rememberSaveable { mutableStateOf<String?>(null) }
    var choiceFor by rememberSaveable { mutableStateOf<String?>(null) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var focus by rememberSaveable { mutableStateOf<String?>(null) }
    var epoch by remember { mutableIntStateOf(0) }
    var notice by remember { mutableStateOf<Int?>(null) }
    var testDetail by remember { mutableStateOf<String?>(null) }
    var states by remember { mutableStateOf<Map<String, SettingState>>(emptyMap()) }
    var live by remember { mutableStateOf<HarnessSdkSessionHost.LiveStatus?>(null) }
    val entries = HarnessSettingCatalog.entries
    // 每个页面自己的滚动位置:离开组合再回来仍停在原处。
    val scrolls = remember { mutableMapOf<String, ScrollState>() }
    fun scrollFor(key: String): ScrollState = scrolls.getOrPut(key) { ScrollState(0) }

    LaunchedEffect(epoch) {
        live = withContext(Dispatchers.IO) { runCatching { host.liveStatus() }.getOrNull() }
    }
    LaunchedEffect(openPhoneOps) {
        if (openPhoneOps) {
            group = SettingGroup.Phone
            onPhoneOpsOpened()
        }
    }
    val wanted = when {
        group != null -> entries.filter { it.group == group }
        else -> entries.filter { it.id in HOME_STATE_IDS }
    }
    LaunchedEffect(group, epoch, activeProvider, configs, providers, roles) {
        states = withContext(Dispatchers.IO) {
            wanted.associate { setting ->
                val value = try {
                    if (setting.binding is SettingBinding.Harness || setting.binding is SettingBinding.Sandbox) {
                        host.withSettingsAccess(appContext) { control -> host.settings { control }.read(setting) }
                    } else service.read(setting)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    HarnessSettingCatalog.readLocal(appContext, setting.binding)
                }
                setting.id to value
            }
        }
    }

    val back: () -> Unit = {
        when {
            choiceFor != null -> choiceFor = null
            editor != null -> editor = null
            destination != null -> { destination = null; epoch++ }
            group != null -> { group = null; focus = null; advanced = false; notice = null }
            query.isNotEmpty() -> query = ""
            else -> onBack()
        }
    }
    BackHandler(choiceFor != null || editor != null || destination != null || group != null || query.isNotEmpty(), onBack = back)

    fun write(setting: HarnessSetting, value: String) {
        scope.launch {
            try {
                val applied = service.write(setting, service.read(setting), JsonPrimitive(value))
                notice = if (applied) null else R.string.hsettings_write_failed
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notice = R.string.hsettings_write_failed
            } finally {
                epoch++
            }
        }
    }

    fun openVendorPermission() {
        val packageName = appContext.packageName
        val candidates = listOf(
            Intent("miui.intent.action.APP_PERM_EDITOR").putExtra("extra_pkgname", packageName),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(Uri.parse("package:$packageName")),
            Intent(Settings.ACTION_SETTINGS),
        )
        candidates.forEach { intent ->
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { appContext.startActivity(intent) }.isSuccess) return
        }
    }

    fun testConnection() {
        if (notice == R.string.hsettings_test_running) return
        notice = R.string.hsettings_test_running
        testDetail = null
        scope.launch {
            val result: JsonObject? = try {
                host.withSettingsAccess(appContext) { control ->
                    val provider = checkNotNull(HarnessSettings(appContext).provider.configured(store))
                    val model = provider.selectedModel(store) ?: return@withSettingsAccess null
                    control.testModelResult(UUID.randomUUID().toString(), provider.route, model)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            val ok = result?.get("ok")?.jsonPrimitive?.booleanOrNull == true
            testDetail = if (ok) null else result?.get("error")?.jsonObject?.let { error ->
                val code = error["code"]?.jsonPrimitive?.contentOrNull
                val message = error["message"]?.jsonPrimitive?.contentOrNull
                listOfNotNull(code, message).joinToString(": ").take(200).ifBlank { null }
            }
            notice = if (ok) R.string.hsettings_test_passed else R.string.hsettings_test_failed
        }
    }

    fun activate(setting: HarnessSetting) {
        setting.editor?.let { editor = setting.id; return }
        setting.action?.let { action ->
            when (action) {
                SettingAction.TestConnection -> testConnection()
                SettingAction.OpenAccessibility -> onFix(Fix.OpenAccessibility)
                SettingAction.OpenPhoneSetup -> destination = NativeSetting.Phone
                SettingAction.OpenShizuku -> {
                    // 没有授权时先给一页“安装授权”，由 Deck 代装并激活；装好授权后才交给 Shizuku 自己。
                    if (!status.shizuku.ready) {
                        destination = NativeSetting.Shizuku
                    } else {
                        val shell = PhoneServices.of(context).shellManager
                        if (!shell.shizuku.openGrantPermissionOrApp(context)) {
                            openInBrowser(context, "https://shizuku.rikka.app/guide/setup/")
                        }
                    }
                }
                SettingAction.OpenVendorPopup, SettingAction.OpenVendorBackgroundPopup -> openVendorPermission()
            }
            return
        }
        when (val binding = setting.binding) {
            is SettingBinding.Native -> when (binding.destination) {
                NativeSetting.Models -> onOpenModels()
                NativeSetting.Skills -> onOpenSkills()
                NativeSetting.AppUpdates -> onOpenAbout()
                NativeSetting.TestModel -> testConnection()
                else -> destination = binding.destination
            }
            is SettingBinding.Preference -> {
                if (setting.choices == listOf("false", "true")) write(setting, (states[setting.id]?.value?.content != "true").toString())
                else choiceFor = setting.id
            }
            is SettingBinding.Harness -> choiceFor = setting.id
            is SettingBinding.Status -> Unit
            is SettingBinding.Sandbox -> Unit
        }
    }

    when {
        choiceFor != null -> {
            val setting = entries.firstOrNull { it.id == choiceFor }
            if (setting == null) {
                LaunchedEffect(Unit) { choiceFor = null }
            } else {
                ChoiceEditor(
                    title = stringResource(setting.title),
                    choices = setting.choices.map { it to settingDisplay(setting, it) },
                    current = states[setting.id]?.value?.content,
                    onSelect = { value -> choiceFor = null; write(setting, value) },
                    onBack = { choiceFor = null },
                )
            }
        }
        editor != null -> {
            val setting = entries.firstOrNull { it.id == editor }
            when (setting?.editor) {
                SettingEditor.ModelDefault -> ModelDefaultEditor(store, { editor = null }, { editor = null; onOpenModels() })
                SettingEditor.PermissionDefault -> PermissionDefaultEditor(onBack = { editor = null })
                SettingEditor.WorkSteps -> {
                    val flags = FeatureFlags.get(appContext)
                    WorkStepsEditor(flags.workStepsLevel(), { level ->
                        flags.setWorkStepsLevel(level)
                        epoch++
                        editor = null
                    }, { editor = null })
                }
                else -> LaunchedEffect(Unit) { editor = null }
            }
        }
        destination != null -> {
            when (val page = checkNotNull(destination)) {
                NativeSetting.Shizuku -> PageScaffold(stringResource(R.string.hsettings_shizuku), { destination = null }) {
                    FooterNote(stringResource(R.string.phone_shizuku_unavailable_note))
                    GroupCard {
                        ListRow(
                            DeckIcons.Shield,
                            stringResource(R.string.phone_shizuku_install_authorize),
                            stringResource(R.string.phone_shizuku_install_authorize_sub),
                            first = true,
                            onClick = {
                                val message = context.getString(R.string.phone_shizuku_install_prompt)
                                (context.applicationContext as? com.meixu6693.dshdeck.DeckApp)?.chat?.input(message)
                                android.widget.Toast.makeText(context, R.string.phone_shizuku_install_queued, android.widget.Toast.LENGTH_SHORT).show()
                                destination = null
                            },
                            modifier = Modifier.testTag("harness-shizuku-install"),
                        ) { RowChevron() }
                    }
                }
                NativeSetting.Phone -> {
                    val shell = remember { PhoneServices.of(context).shellManager }
                    val guide = { openInBrowser(context, "https://shizuku.rikka.app/guide/setup/"); Unit }
                    PhoneOpsScreen(status, androidRelease,
                        onProblem = { problem -> StatusCopy.directFix(problem)?.let(onFix) },
                        onRepair = { onFix(Fix.RepairPhoneHelper) }, onUnpair = { onFix(Fix.UnpairPhoneHelper) },
                        onBack = { destination = null },
                        onSelectTransport = { shell.engine.selectTransport(it) },
                        onGrantShizuku = { if (!shell.shizuku.openGrantPermissionOrApp(context)) guide() },
                        onOpenShizukuGuide = guide,
                        onRefreshShizuku = { shell.refreshShizukuAsync() })
                }
                NativeSetting.Apps -> AppAccessScreen(onBack = { destination = null })
                NativeSetting.Storage -> SandboxScreen { destination = null }
                NativeSetting.Backup -> BackupScreen(onBack = { destination = null })
                NativeSetting.Notifications -> NotificationsScreen(status, onFix) { destination = null }
                NativeSetting.Runtime -> PageScaffold(stringResource(R.string.harness_runtime_updates), { destination = null },
                    scrollState = scrollFor("dest-${page.wire}")) {
                    RuntimePanel(remember { HarnessSettings(appContext) }, onOpenAbout, standalone = true)
                }
                NativeSetting.Maintenance -> PageScaffold(stringResource(R.string.hsettings_runtime_maintenance), { destination = null },
                    scrollState = scrollFor("dest-${page.wire}")) {
                    RuntimePanel(remember { HarnessSettings(appContext) }, onOpenAbout, standalone = true)
                }
                NativeSetting.Plugins ->
                    HarnessManagedPluginsScreen({ host.withSettingsAccess(appContext) { it } }, { destination = null })
                NativeSetting.PluginIndex ->
                    HarnessPluginIndexScreen({ host.withSettingsAccess(appContext) { it } }, { destination = null })
                NativeSetting.Mcp -> if (mcpStore != null) McpServersScreen(mcpStore) { destination = null }
                    else RuntimePlaceholder(stringResource(R.string.hsettings_mcp), { destination = null })
                NativeSetting.Bash -> BashDetailPage({ destination = null })
                NativeSetting.Credentials ->
                    HarnessCredentialsScreen({ host.withSettingsAccess(appContext) { it } }, { destination = null })
                NativeSetting.Memory ->
                    HarnessMemorySettingsScreen({ host.withSettingsAccess(appContext) { it } }, { destination = null })
                NativeSetting.WebSearch ->
                    HarnessWebSearchSettings({ host.withSettingsAccess(appContext) { it } }, { destination = null })
                NativeSetting.Tuning -> HarnessDshSettingsScreen(
                    control = { host.withSettingsAccess(appContext) { it } },
                    title = stringResource(R.string.hsettings_tuning),
                    keywords = listOf("tuning", "thinking", "reasoning"),
                    onBack = { destination = null },
                )
                NativeSetting.SessionLog -> HarnessDshSettingsScreen(
                    control = { host.withSettingsAccess(appContext) { it } },
                    title = stringResource(R.string.hsettings_session_log),
                    keywords = listOf("session", "log"),
                    onBack = { destination = null },
                )
                NativeSetting.Usage -> if (usage != null) UsageScreen(usage, store) { destination = null }
                    else RuntimePlaceholder(stringResource(R.string.hsettings_usage), { destination = null })
                NativeSetting.Diagnostics -> DiagnosticsPage(appContext, check, live, { destination = null })
                NativeSetting.Providers ->
                    HarnessManagedProvidersScreen({ host.withSettingsAccess(appContext) { it } }, { destination = null })
                NativeSetting.Models, NativeSetting.Skills, NativeSetting.AppUpdates,
                NativeSetting.TestModel -> LaunchedEffect(Unit) { destination = null }
            }
        }
        group != null -> {
            val selectedGroup = group!!
            val items = entries.filter { it.group == selectedGroup }
            PageScaffold(stringResource(selectedGroup.title), back, scrollState = scrollFor("group-${selectedGroup.name}")) {
                items.filterNot { it.advanced }.groupBy { it.section }.toSortedMap().forEach { (_, rows) ->
                    GroupCard {
                        rows.forEachIndexed { i, setting -> SettingRow(setting, states[setting.id], i == 0, { activate(setting) }) }
                    }
                }
                if (items.any { it.advanced }) {
                    GroupCard {
                        ListRow(DeckIcons.Gear, stringResource(R.string.hsettings_more_display), first = true,
                            modifier = Modifier.testTag("setting-advanced"), onClick = { advanced = !advanced }) {
                            Icon(if (advanced) DeckIcons.Up else DeckIcons.Down, null)
                        }
                    }
                    if (advanced) GroupCard {
                        items.filter { it.advanced }.forEachIndexed { i, setting ->
                            SettingRow(setting, states[setting.id], i == 0, { activate(setting) })
                        }
                    }
                }
                notice?.let { FooterNote(stringResource(it)) }
                testDetail?.let { FooterNote(it) }
            }
        }
        else -> {
            PageScaffold(stringResource(R.string.hsettings_title), back, scrollState = scrollFor("home")) {
                DeckTextField(query, { query = it }, Modifier.fillMaxWidth().testTag("harness-settings-search"),
                    label = { Text(stringResource(R.string.hsettings_search)) }, singleLine = true,
                    leadingIcon = { Icon(DeckIcons.Search, null) },
                    trailingIcon = if (query.isEmpty()) null else ({
                        TextButton({ query = ""; focusManager.clearFocus() }) { Text(stringResource(R.string.hsettings_clear)) }
                    }))
                if (query.isBlank()) {
                    HarnessSettingCatalog.home.forEach { rows ->
                        GroupCard {
                            rows.forEachIndexed { i, row ->
                                when (row) {
                                    is String -> {
                                        val setting = entries.first { it.id == row }
                                        SettingRow(setting, states[setting.id], i == 0, { activate(setting) })
                                    }
                                    is SettingGroup -> CategoryRow(row, i == 0) {
                                        group = row; advanced = false; focus = null; focusManager.clearFocus()
                                    }
                                }
                            }
                        }
                    }
                } else {
                    val results = entries.filter { it.matches(context, query) }
                    if (results.isEmpty()) FooterNote(stringResource(R.string.hsettings_no_results))
                    else GroupCard {
                        results.forEachIndexed { i, setting ->
                            ListRow(setting.group.icon(), stringResource(setting.title), stringResource(setting.group.title),
                                first = i == 0, modifier = Modifier.testTag("setting-result-${setting.id}"),
                                onClick = {
                                    focusManager.clearFocus()
                                    if (setting.editor != null) {
                                        editor = setting.id
                                    } else {
                                        group = setting.group
                                        advanced = setting.advanced
                                        focus = setting.id
                                    }
                                }) { RowChevron() }
                        }
                    }
                }
            }
        }
    }
}

private const val HOME_STATE_IDS = "model.current,model.accounts,workspace.files,preferences.steps"

@Composable
private fun CategoryRow(group: SettingGroup, first: Boolean, onClick: () -> Unit) {
    ListRow(group.icon(), stringResource(group.title), first = first,
        modifier = Modifier.testTag("setting-group-${group.name.lowercase()}"), onClick = onClick) { RowChevron() }
}

@Composable
private fun SettingRow(
    setting: HarnessSetting,
    state: SettingState?,
    first: Boolean,
    onClick: () -> Unit,
) {
    val raw = state?.value?.content
    val boolean = setting.binding is SettingBinding.Preference &&
        setting.choices == listOf("false", "true") && setting.editor == null
    ListRow(
        icon = null,
        title = stringResource(setting.title),
        first = first,
        modifier = Modifier.testTag("setting-${setting.id}"),
        onClick = if (boolean) {
            { onClick() }
        } else if (setting.opensEditor) onClick else null,
    ) {
        if (boolean) {
            DeckSwitch(raw == "true", { onClick() }, Modifier.testTag("setting-switch-${setting.id}"))
        } else {
            settingRowValue(setting, state)?.let { RowValue(it) }
            if (setting.opensEditor) RowChevron()
        }
    }
}

@Composable
private fun settingRowValue(setting: HarnessSetting, state: SettingState?): String? {
    val raw = state?.value?.content ?: return settingValueFallback(setting, state)
    return when (setting.id) {
        "tools.bash" -> stringResource(when (raw) {
            "ready" -> R.string.hsettings_state_ready
            "unavailable" -> R.string.hsettings_unavailable
            else -> R.string.hsettings_not_checked
        })
        "workspace.files" -> permissionModeLabel(raw)
        "preferences.language" -> AppLanguage.entries.firstOrNull { it.name == raw }?.let { languageLabel(it) }
        "preferences.appearance" -> stringResource(when (raw) {
            "System" -> R.string.appearance_system
            "Light" -> R.string.appearance_light
            "Dark" -> R.string.appearance_dark
            else -> R.string.appearance_system
        })
        "preferences.accent" -> ThemeAccent.entries.firstOrNull { it.name == raw }?.let { accentLabel(it) }
        "preferences.steps" -> WorkStepsLevel.entries.firstOrNull { it.name == raw }?.let { stringResource(it.label()) }
        "updates.channel" -> raw
        "phone.assistant" -> when (raw) {
            "Auto" -> stringResource(R.string.phone_transport_auto)
            "WirelessDebugging" -> stringResource(R.string.phone_transport_wireless)
            "Shizuku" -> stringResource(R.string.phone_transport_shizuku)
            else -> raw
        }
        else -> when (raw) {
            "true" -> stringResource(R.string.hsettings_state_on)
            "false" -> stringResource(R.string.hsettings_state_off)
            "on" -> stringResource(R.string.hsettings_state_on)
            "off" -> stringResource(R.string.hsettings_state_off)
            "enabled_not_running" -> stringResource(R.string.hsettings_state_enabled_not_running)
            "allowed" -> stringResource(R.string.hsettings_state_allowed)
            "denied" -> stringResource(R.string.hsettings_state_denied)
            "needs_check" -> stringResource(R.string.hsettings_state_needs_check)
            "ready" -> stringResource(R.string.hsettings_state_ready)
            "not_installed" -> stringResource(R.string.hsettings_state_not_installed)
            "not_running" -> stringResource(R.string.hsettings_state_not_running)
            "permission_needed" -> stringResource(R.string.hsettings_state_permission_needed)
            "unavailable" -> stringResource(R.string.hsettings_unavailable)
            else -> raw
        }
    }
}

@Composable
private fun settingValueFallback(setting: HarnessSetting, state: SettingState?): String? =
    state?.configured?.let { stringResource(if (it) R.string.hsettings_configured else R.string.hsettings_unconfigured) }
        ?: if (setting.binding is SettingBinding.Native) null else null

@Composable
private fun settingDisplay(setting: HarnessSetting, value: String): String = when (setting.id) {
    "workspace.files" -> permissionModeLabel(value)
    "preferences.language" -> AppLanguage.entries.firstOrNull { it.name == value }?.let { languageLabel(it) } ?: value
    "preferences.appearance" -> stringResource(when (value) {
        "System" -> R.string.appearance_system
        "Light" -> R.string.appearance_light
        "Dark" -> R.string.appearance_dark
        else -> R.string.appearance_system
    })
    "preferences.accent" -> ThemeAccent.entries.firstOrNull { it.name == value }?.let { accentLabel(it) } ?: value
    "preferences.steps" -> WorkStepsLevel.entries.firstOrNull { it.name == value }?.let { stringResource(it.label()) } ?: value
    else -> when (value) {
        "true" -> stringResource(R.string.hsettings_state_on)
        "false" -> stringResource(R.string.hsettings_state_off)
        else -> value
    }
}


@Composable
private fun BashDetailPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    var live by remember { mutableStateOf<HarnessSdkSessionHost.LiveStatus?>(null) }
    var probing by remember { mutableStateOf(true) }
    var epoch by remember { mutableIntStateOf(0) }
    LaunchedEffect(epoch) {
        probing = true
        live = withContext(Dispatchers.IO) {
            withHarnessHost(appContext) { HarnessSdkSessionHost.get(appContext).liveStatus() }
        }
        probing = false
    }
    val bash = live?.bash
    val limits = live?.bashLimits
    val configuredByDsh = stringResource(R.string.hsettings_configured_by_dsh)
    val timeoutMs = limits?.timeoutMs?.takeIf { it > 0 }
    val maxOutputBytes = limits?.maxOutputBytes?.takeIf { it > 0 }
    val timeout = if (timeoutMs != null) stringResource(R.string.hsettings_bash_seconds, timeoutMs / 1000) else configuredByDsh
    val output = if (maxOutputBytes != null) android.text.format.Formatter.formatShortFileSize(context, maxOutputBytes) else configuredByDsh
    val state = when {
        probing -> stringResource(R.string.hsettings_checking)
        bash?.ready == true -> stringResource(R.string.hsettings_state_ready)
        live == null -> stringResource(R.string.hsettings_bash_host_offline)
        else -> stringResource(R.string.hsettings_unavailable)
    }
    PageScaffold(stringResource(R.string.hsettings_bash), onBack, scrollState = rememberScrollState()) {
        GroupCard {
            ListRow(DeckIcons.Terminal, stringResource(R.string.hsettings_bash), first = true) { RowValue(state) }
            ListRow(DeckIcons.Spark, "abwrap / libdeckrun") {
                RowValue(stringResource(if (bash?.listening == true) R.string.hsettings_state_ready else R.string.hsettings_state_not_running))
            }
            ListRow(DeckIcons.Clock, stringResource(R.string.hsettings_bash_timeout)) { RowValue(timeout) }
            ListRow(DeckIcons.Folder, stringResource(R.string.hsettings_bash_output)) { RowValue(output) }
            ListRow(DeckIcons.Gear, stringResource(R.string.hsettings_bash_isolation)) {
                RowValue(stringResource(R.string.hsettings_bash_isolation_value))
            }
        }
        if (bash != null && !bash.ready) FooterNote(bash.detail)
        if (!probing && live == null) FooterNote(stringResource(R.string.hsettings_bash_host_offline))
        TextButton(onClick = { epoch++ }, enabled = !probing) {
            Text(stringResource(R.string.hsettings_check_again))
        }
    }
}

@Composable
private fun DiagnosticsPage(context: Context, check: Prerequisites.Check, live: HarnessSdkSessionHost.LiveStatus?, onBack: () -> Unit) {
    val runtime = remember { HarnessRuntime(context).activeIdentity }
    PageScaffold(stringResource(R.string.hsettings_diagnostics), onBack, scrollState = rememberScrollState()) {
        GroupCard {
            ListRow(DeckIcons.Spark, stringResource(R.string.harness_runtime_version), first = true) {
                RowValue(runtime?.version ?: stringResource(R.string.hsettings_unavailable))
            }
            ListRow(DeckIcons.Phone, stringResource(R.string.hsettings_phone)) {
                RowValue(stringResource(if (check.phoneReady) R.string.hsettings_state_ready else R.string.hsettings_unavailable))
            }
            ListRow(DeckIcons.Terminal, stringResource(R.string.hsettings_bash)) {
                RowValue(stringResource(if (live?.bash?.ready == true) R.string.hsettings_state_ready else R.string.hsettings_unavailable))
            }
            ListRow(DeckIcons.Gear, "deck_settings") {
                RowValue(stringResource(if (live?.settingsReady == true) R.string.hsettings_state_ready else R.string.hsettings_unavailable))
            }
        }
    }
}

@Composable
private fun RuntimePlaceholder(title: String, onBack: () -> Unit) {
    PageScaffold(title, onBack, scrollState = rememberScrollState()) {
        FooterNote(stringResource(R.string.hsettings_runtime_unavailable))
    }
}

@Composable
private fun PluginsPage(
    context: Context,
    registry: PluginRegistry?,
    live: HarnessSdkSessionHost.LiveStatus?,
    host: HarnessSdkSessionHost,
    onBack: () -> Unit,
) {
    if (registry != null) {
        PluginsScreen(registry, onBack = onBack)
        return
    }
    val runtime = remember { HarnessRuntime(context) }
    var plugins by remember { mutableStateOf<kotlinx.serialization.json.JsonObject?>(null) }
    LaunchedEffect(runtime.installed) {
        if (runtime.installed) {
            plugins = try {
                host.withSettingsAccess(context) { it.pluginStatus() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
    }
    PageScaffold(stringResource(R.string.hsettings_plugins), onBack, scrollState = rememberScrollState()) {
        GroupCard {
            ListRow(DeckIcons.Apps, "DeepSeek Harness", first = true) {
                val active = (plugins?.get("active") as? JsonPrimitive)?.intOrNull
                val failed = (plugins?.get("failed") as? JsonPrimitive)?.intOrNull
                RowValue(if (active != null && failed != null) stringResource(R.string.hsettings_plugin_status, active, failed)
                else stringResource(R.string.hsettings_unavailable))
            }
            ListRow(DeckIcons.Phone, "deck_phone") {
                RowValue(stringResource(if (live?.phoneReady == true) R.string.hsettings_state_ready else R.string.hsettings_unavailable))
            }
            ListRow(DeckIcons.Gear, "deck_settings") {
                RowValue(stringResource(if (live?.settingsReady == true) R.string.hsettings_state_ready else R.string.hsettings_unavailable))
            }
        }
        FooterNote(stringResource(R.string.hsettings_permission_manage))
    }
}

private fun SettingGroup.icon() = when (this) {
    SettingGroup.Model -> DeckIcons.Spark
    SettingGroup.Phone -> DeckIcons.Phone
    SettingGroup.Workspace -> DeckIcons.Folder
    SettingGroup.Tools -> DeckIcons.Apps
    SettingGroup.Preferences -> DeckIcons.Gear
    SettingGroup.Updates -> DeckIcons.Refresh
}

private suspend fun <T> HarnessSdkSessionHost.withSettingsAccess(
    context: android.content.Context,
    block: suspend (HarnessHostControl) -> T,
): T {
    val access = HarnessAccess.open(context)
    return withControl(access.sandbox, access.configuration, block)
}
