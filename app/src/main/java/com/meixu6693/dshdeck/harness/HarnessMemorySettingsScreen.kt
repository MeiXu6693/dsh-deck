package com.meixu6693.dshdeck.harness

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.ui.components.EmptyNote
import com.meixu6693.dshdeck.ui.components.FooterNote
import com.meixu6693.dshdeck.ui.components.GroupCard
import com.meixu6693.dshdeck.ui.components.ListRow
import com.meixu6693.dshdeck.ui.components.DeckDialog
import com.meixu6693.dshdeck.ui.components.DeckTextField
import com.meixu6693.dshdeck.ui.components.RowChevron
import com.meixu6693.dshdeck.ui.components.RowValue
import com.meixu6693.dshdeck.ui.components.SubPage
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Composable
internal fun HarnessMemorySettingsScreen(
    control: suspend () -> HarnessHostControl,
    onBack: () -> Unit,
) {
    val appContext = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val prefs = remember { appContext.getSharedPreferences("harness-memory", android.content.Context.MODE_PRIVATE) }
    var bundle by remember { mutableStateOf<ManagedBundleRow?>(null) }
    var fields by remember { mutableStateOf<List<DshSettingField>>(emptyList()) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var epoch by remember { mutableIntStateOf(0) }
    var choiceFor by remember { mutableStateOf<DshSettingField?>(null) }
    var editFor by remember { mutableStateOf<DshSettingField?>(null) }
    var editText by remember { mutableStateOf("") }

    LaunchedEffect(epoch) {
        loadError = null
        try {
            val catalog = withTimeout(45_000) {
                withContext(Dispatchers.IO) { HarnessPluginCatalog.load(control()) }
            }
            val settings = withTimeout(45_000) {
                withContext(Dispatchers.IO) { DshSettingsCatalog.load(control()) }
            }
            val loaded = catalog.bundles.firstOrNull { it.name == "dsh-mnemon" }
            bundle = loaded
            fields = settings.fields.filter { it.namespace == "mnemon" }
            if (loaded != null) {
                if (!loaded.enabled && !prefs.getBoolean("mnemonBundleEnabled", false)) {
                    prefs.edit().putBoolean("mnemonBundleEnabled", true).apply()
                    runCatching { HarnessPluginCatalog.setBundleEnabled(control(), "dsh-mnemon", true) }
                    epoch++
                    return@LaunchedEffect
                }
                if (loaded.enabled && !prefs.getBoolean("mnemonDefaultsApplied", false)) {
                    prefs.edit().putBoolean("mnemonDefaultsApplied", true).apply()
                    val rows = loaded.rows
                    val main = rows.firstOrNull { it.moduleName.contains("strategy-default-three-tier") }
                    val auto = rows.firstOrNull { it.moduleName.contains("auto-capture") }
                    runCatching { main?.takeIf { !it.enabled }?.let { HarnessPluginCatalog.setPluginEnabled(control(), it.entryId, true) } }
                    runCatching { auto?.takeIf { !it.enabled }?.let { HarnessPluginCatalog.setPluginEnabled(control(), it.entryId, true) } }
                    epoch++
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            bundle = null
            fields = emptyList()
            loadError = failure.message?.takeIf { it.isNotBlank() } ?: "无法读取 dsh-mnemon 状态"
        }
    }

    fun writeField(field: DshSettingField, value: String) {
        if (busy) return
        scope.launch {
            busy = true
            try {
                control().writeSettingPath(field.namespace, field.path, JsonPrimitive(value), field.revision)
                HarnessCatalogCache.invalidate(HarnessCatalogCache.SETTINGS_CATALOG)
                epoch++
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                loadError = failure.message?.takeIf { it.isNotBlank() } ?: "保存记忆设置失败"
            } finally {
                busy = false
            }
        }
    }

    fun toggleEntry(row: ManagedPluginRow, enabled: Boolean) {
        if (busy) return
        scope.launch {
            busy = true
            try {
                val change = HarnessPluginCatalog.setPluginEnabled(control(), row.entryId, enabled)
                if (!change.ok) loadError = change.failureCode ?: change.errorCode ?: "切换记忆组件失败"
                HarnessCatalogCache.invalidate(HarnessCatalogCache.PLUGIN_LIST)
                epoch++
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                loadError = failure.message?.takeIf { it.isNotBlank() } ?: "切换记忆组件失败"
            } finally {
                busy = false
            }
        }
    }

    fun setBundleEnabled(enabled: Boolean) {
        if (busy) return
        scope.launch {
            busy = true
            try {
                val change = HarnessPluginCatalog.setBundleEnabled(control(), "dsh-mnemon", enabled)
                if (!change.ok) loadError = change.failureCode ?: change.errorCode ?: "切换记忆插件失败"
                HarnessCatalogCache.invalidate(HarnessCatalogCache.PLUGIN_LIST)
                epoch++
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                loadError = failure.message?.takeIf { it.isNotBlank() } ?: "切换记忆插件失败"
            } finally {
                busy = false
            }
        }
    }

    SubPage(title = "记忆", onBack = onBack) {
        val current = bundle
        if (loadError != null && current == null) {
            EmptyNote(loadError ?: "无法读取记忆状态")
            TextButton(onClick = { epoch++ }, modifier = Modifier.testTag("memory-retry")) { Text("重试") }
        } else if (current == null) {
            EmptyNote("正在读取 dsh-mnemon…")
        } else {
            GroupCard {
                ListRow(
                    icon = null,
                    title = "dsh-mnemon",
                    subtitle = current.version ?: "内置插件",
                    first = true,
                    detail = if (current.enabled) "已启用" else "已停用",
                    trailing = {
                        Switch(
                            checked = current.enabled,
                            enabled = !busy,
                            onCheckedChange = ::setBundleEnabled,
                            modifier = Modifier.testTag("memory-plugin-enabled"),
                        )
                    },
                )
                ListRow(
                    icon = null,
                    title = "记忆组合",
                    subtitle = "分层策略 · 运行时记忆 / 项目档案 / 记忆空间",
                )
            }
            val rows = current.rows
            val enhancements = rows.filter { row ->
                row.moduleName.contains("auto-capture") || row.moduleName.contains("light-context") ||
                    row.moduleName.contains("scoped")
            }
            val strategies = rows.filter { it.moduleName.contains("strategy") && it !in enhancements }
            if (strategies.isNotEmpty()) {
                GroupCard {
                    strategies.forEachIndexed { index, row ->
                        ListRow(
                            icon = null,
                            title = row.title ?: row.moduleName,
                            subtitle = row.moduleName,
                            first = index == 0,
                            trailing = {
                                Switch(
                                    checked = row.enabled,
                                    enabled = !busy && row.readOnlyReason == null,
                                    onCheckedChange = { next ->
                                        if (next) {
                                            strategies.filter { it.enabled && it.entryId != row.entryId }
                                                .forEach { other -> toggleEntry(other, false) }
                                        }
                                        toggleEntry(row, next)
                                    },
                                )
                            },
                        )
                    }
                }
            }
            val sources = rows.filter { row ->
                row.moduleName.contains("source") && !row.moduleName.contains("skills")
            }
            if (sources.isNotEmpty()) {
                GroupCard {
                    sources.forEachIndexed { index, row ->
                        ListRow(
                            icon = null,
                            title = row.title ?: row.moduleName,
                            first = index == 0,
                            trailing = {
                                Switch(
                                    checked = row.enabled,
                                    enabled = !busy && row.readOnlyReason == null,
                                    onCheckedChange = { toggleEntry(row, it) },
                                )
                            },
                        )
                    }
                }
            }
            if (enhancements.isNotEmpty()) {
                GroupCard {
                    enhancements.forEachIndexed { index, row ->
                        ListRow(
                            icon = null,
                            title = row.title ?: row.moduleName,
                            subtitle = if (row.moduleName.contains("auto-capture")) "自动判断并保存值得长期保留的事实" else null,
                            first = index == 0,
                            trailing = {
                                Switch(
                                    checked = row.enabled,
                                    enabled = !busy && row.readOnlyReason == null,
                                    onCheckedChange = { toggleEntry(row, it) },
                                )
                            },
                        )
                    }
                }
            }
            val storage = fields.filter { field ->
                val key = field.key.lowercase()
                key.contains("storage") || key.contains("datadir") || key.contains("memorylimit") ||
                    key.contains("userlimit") || key.contains("excluded")
            }
            if (storage.isNotEmpty()) {
                GroupCard {
                    storage.forEachIndexed { index, field ->
                        DshSettingRow(
                            field = field,
                            writable = true,
                            first = index == 0,
                            onChoice = { choiceFor = field },
                            onText = {
                                editText = field.valueText.orEmpty()
                                editFor = field
                            },
                            onToggle = { writeField(field, it.toString()) },
                        )
                    }
                }
            }
            val rest = fields - storage.toSet()
            if (rest.isNotEmpty()) {
                GroupCard {
                    rest.take(24).forEachIndexed { index, field ->
                        DshSettingRow(
                            field = field,
                            writable = true,
                            first = index == 0,
                            onChoice = { choiceFor = field },
                            onText = {
                                editText = field.valueText.orEmpty()
                                editFor = field
                            },
                            onToggle = { writeField(field, it.toString()) },
                        )
                    }
                }
            }
            FooterNote("记忆由 dsh-mnemon 提供；自动捕获默认开启。修改后由插件在下一轮生效。")
        }
    }

    choiceFor?.let { field ->
        DeckDialog(
            onDismissRequest = { choiceFor = null },
            title = { Text(field.label) },
            text = {
                Column(Modifier.fillMaxWidth().selectableGroup()) {
                    field.choices.forEach { choice ->
                        Row(
                            Modifier.fillMaxWidth()
                                .selectable(choice.value == field.valueText, role = Role.RadioButton) {
                                    choiceFor = null
                                    writeField(field, choice.value)
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(choice.value == field.valueText, onClick = null)
                            Text(choice.value, Modifier.padding(start = 12.dp))
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { choiceFor = null }) { Text("取消") } },
        )
    }

    editFor?.let { field ->
        DeckDialog(
            onDismissRequest = { editFor = null },
            title = { Text(field.label) },
            text = {
                DeckTextField(
                    value = editText,
                    onValueChange = { editText = it },
                    label = { Text(field.key) },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    editFor = null
                    writeField(field, editText)
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { editFor = null }) { Text("取消") } },
        )
    }
}
