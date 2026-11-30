package com.meixu6693.dshdeck.harness

import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import com.meixu6693.dshdeck.ui.components.EmptyNote
import com.meixu6693.dshdeck.ui.components.FooterNote
import com.meixu6693.dshdeck.ui.components.GroupCard
import com.meixu6693.dshdeck.ui.components.ListRow
import com.meixu6693.dshdeck.ui.components.RowChevron
import com.meixu6693.dshdeck.ui.components.RowValue
import com.meixu6693.dshdeck.ui.components.SubPage
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * 网页搜索页：只从 DSH 的 `settings/catalog` 里挑 web-search 命名空间的字段，
 * 把 enabled / engine / 结果数量 / 超时四项提到前面，其余原始字段收进“高级设置”。
 *
 * 字段改名或宿主版本变化时按 id/path 关键字重新匹配；完全找不到 web-search 命名空间时
 * 回退成原始设置列表并说明，不假装这四项目前可编辑。
 * 目录先走 [HarnessCatalogCache] 的本地缓存，后台再刷新；写回成功后清缓存并重拉 revision。
 */
@Composable
internal fun HarnessWebSearchSettings(
    control: suspend () -> HarnessHostControl,
    onBack: () -> Unit,
) {
    val appContext = LocalContext.current.applicationContext
    remember(appContext) { HarnessCatalogCache.attach(appContext) }
    val scope = rememberCoroutineScope()
    val cachedAtLaunch = remember { HarnessCatalogCache.peek(HarnessCatalogCache.SETTINGS_CATALOG) }
    var catalog by remember { mutableStateOf(cachedAtLaunch?.asDshSettingsCatalog()) }
    var fetchedAt by remember { mutableStateOf(cachedAtLaunch?.fetchedAt) }
    var refreshing by remember { mutableStateOf(false) }
    var refreshError by remember { mutableStateOf<String?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var advanced by remember { mutableStateOf(false) }
    var choiceFor by remember { mutableStateOf<DshSettingField?>(null) }
    var editFor by remember { mutableStateOf<DshSettingField?>(null) }
    var epoch by remember { mutableIntStateOf(0) }

    suspend fun refreshCatalog() {
        refreshError = null
        loadError = null
        refreshing = true
        try {
            // 先垫缓存：磁盘里的旧目录也能立刻渲染，后台再对一遍宿主。
            val cached = HarnessCatalogCache.cached(HarnessCatalogCache.SETTINGS_CATALOG)
            if (cached != null) {
                cached.asDshSettingsCatalog()?.let { parsed ->
                    if (catalog == null) catalog = parsed
                    if (fetchedAt == null) fetchedAt = cached.fetchedAt
                }
            }
            val loaded = withTimeout(45_000) {
                HarnessCatalogCache.load(HarnessCatalogCache.SETTINGS_CATALOG, force = true) {
                    control().settingsCatalog()
                }
            }
            catalog = loaded.entry.asDshSettingsCatalog()
                ?: throw IllegalStateException("DSH 设置目录格式无法识别")
            fetchedAt = loaded.entry.fetchedAt
            loaded.failure?.let { refreshError = "刷新失败，继续显示缓存：" + harnessFailureText(it, "宿主暂时不可达") }
        } catch (timeout: TimeoutCancellationException) {
            if (catalog == null) loadError = "读取 DSH 网页搜索设置超时" else refreshError = "刷新超时，继续显示缓存"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            val message = harnessFailureText(failure, "宿主暂时不可达")
            if (catalog == null) loadError = message else refreshError = "刷新失败，继续显示当前数据：" + message
        } finally {
            refreshing = false
        }
    }

    fun write(field: DshSettingField, value: JsonElement) {
        if (busy) return
        busy = true
        notice = null
        scope.launch {
            try {
                control().writeSettingPath(field.namespace, field.path, value, field.revision)
                HarnessCatalogCache.invalidate(HarnessCatalogCache.SETTINGS_CATALOG)
                notice = "已写入 DSH"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: HarnessControlException) {
                notice = if (failure.code == "settings_conflict") "设置已在别处修改，正在重新读取"
                    else failure.message?.takeIf { it.isNotBlank() } ?: "写入失败"
            } catch (failure: Exception) {
                notice = if (failure is java.io.IOException) "宿主暂时不可达"
                    else failure.message?.takeIf { it.isNotBlank() } ?: "写入失败"
            } finally {
                busy = false
                epoch++
            }
        }
    }

    LaunchedEffect(epoch) { refreshCatalog() }

    val choosing = choiceFor
    BackHandler(enabled = choosing != null) { choiceFor = null }
    if (choosing != null) {
        ChoiceEditor(
            title = choosing.label,
            choices = choosing.choices.map { it.value to it.value },
            current = choosing.valueText,
            onSelect = { selected ->
                choiceFor = null
                val value = choosing.choices.firstOrNull { it.value == selected }?.element
                    ?: JsonPrimitive(selected)
                write(choosing, value)
            },
            onBack = { choiceFor = null },
        )
    } else {
        SubPage(
            title = "网页搜索",
            onBack = onBack,
            refreshing = refreshing,
            onRefresh = { epoch++ },
            refreshLabel = fetchedAt?.let { "更新于 ${harnessCatalogAgeLabel(it)}" } ?: if (refreshing) "正在读取…" else null,
        ) {
            val state = catalog
            when {
                loadError != null -> {
                    EmptyNote(loadError ?: "宿主暂时不可达")
                    TextButton(
                        onClick = { epoch++ },
                        modifier = Modifier.testTag("web-search-retry"),
                    ) { Text("重试") }
                }
                state == null -> EmptyNote("正在读取 DSH 网页搜索设置…")
                else -> {
                    refreshError?.let { FooterNote(it, color = DeckTheme.colors.warn) }
                    val layout = state.webSearchLayout()
                    if (!layout.namespaceFound) {
                        FooterNote(
                            "DSH 的设置目录里没有 web-search 命名空间；下面回退成原始设置列表，" +
                                "字段与含义由 DSH 运行时决定。",
                            color = DeckTheme.colors.warn,
                        )
                    } else {
                        GroupCard {
                            WebSearchSlot.entries.forEachIndexed { index, slot ->
                                WebSearchSlotRow(
                                    slot = slot,
                                    field = layout.slots[slot],
                                    writable = state.writable,
                                    busy = busy,
                                    first = index == 0,
                                    onChoice = { choiceFor = it },
                                    onText = { editFor = it },
                                    onToggle = { field, next -> write(field, JsonPrimitive(next)) },
                                )
                            }
                        }
                    }
                    val rawFields = if (layout.namespaceFound) layout.advanced else layout.fallback
                    if (rawFields.isNotEmpty()) {
                        if (layout.namespaceFound) {
                            GroupCard {
                                ListRow(
                                    icon = null,
                                    title = "高级设置",
                                    subtitle = "其余 " + rawFields.size + " 个 DSH 原始字段",
                                    first = true,
                                    onClick = { advanced = !advanced },
                                ) {
                                    RowValue(if (advanced) "收起" else "展开")
                                    RowChevron()
                                }
                            }
                        }
                        if (!layout.namespaceFound || advanced) {
                            rawFields.groupBy { it.namespace }.toSortedMap().forEach { (_, fields) ->
                                GroupCard {
                                    fields.forEachIndexed { index, field ->
                                        DshSettingRow(
                                            field = field,
                                            writable = state.writable,
                                            first = index == 0,
                                            onChoice = { choiceFor = field },
                                            onText = { editFor = field },
                                            onToggle = { next -> write(field, JsonPrimitive(next)) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (!state.writable) FooterNote("DSH 当前报告设置为只读。")
                    notice?.let { FooterNote(it) }
                    FooterNote("字段、可选值与 revision 都由 DSH 的 settings/catalog 提供；修改会写回 settings/write-path。")
                }
            }
        }
    }

    editFor?.let { field ->
        DshSettingTextEditor(
            field = field,
            busy = busy,
            onDismiss = { editFor = null },
            onConfirm = { text ->
                editFor = null
                write(field, webSearchJsonValue(field, text))
            },
        )
    }
}

/** 网页搜索的四项固定入口；顺序就是页面顺序。 */
private enum class WebSearchSlot(val title: String, val tag: String) {
    Enabled("启用", "enabled"),
    Engine("搜索引擎", "engine"),
    Results("结果数量", "results"),
    Timeout("超时", "timeout"),
}

private data class WebSearchLayout(
    val namespaceFound: Boolean,
    val slots: Map<WebSearchSlot, DshSettingField>,
    val advanced: List<DshSettingField>,
    val fallback: List<DshSettingField>,
)

private fun DshSettingsCatalog.webSearchLayout(): WebSearchLayout {
    val primary = fields.filter { it.namespace.looksLikeWebSearchNamespace() }
    if (primary.isEmpty()) {
        // 宿主没有 web-search 命名空间（版本差异/被裁掉）：退回原始列表，别伪造四行。
        val related = fields.filter { it.matches(listOf("web", "search")) }
        return WebSearchLayout(false, emptyMap(), emptyList(), related.ifEmpty { fields })
    }
    val remaining = primary.toMutableList()
    val slots = linkedMapOf<WebSearchSlot, DshSettingField>()
    fun claim(slot: WebSearchSlot, candidate: DshSettingField?) {
        if (candidate != null && slots[slot] == null) {
            slots[slot] = candidate
            remaining.remove(candidate)
        }
    }
    claim(WebSearchSlot.Timeout, remaining.firstOrNull { WebSearchSlot.Timeout.matches(it) })
    claim(WebSearchSlot.Results, remaining.firstOrNull { WebSearchSlot.Results.matches(it) })
    claim(WebSearchSlot.Engine, remaining.firstOrNull { WebSearchSlot.Engine.matches(it) })
    claim(WebSearchSlot.Enabled, remaining.firstOrNull { WebSearchSlot.Enabled.matches(it) })
    if (slots[WebSearchSlot.Enabled] == null) {
        claim(WebSearchSlot.Enabled, remaining.firstOrNull { it.type == "boolean" })
    }
    return WebSearchLayout(true, slots, remaining.toList(), emptyList())
}

private fun String.looksLikeWebSearchNamespace(): Boolean {
    val namespace = lowercase(Locale.ROOT).replace("_", "-")
    if (namespace.isEmpty()) return false
    if (namespace == "web" || namespace == "websearch" || namespace == "web-search") return true
    return namespace.contains("web") && namespace.contains("search")
}

/** 只看字段 id/path，不看标题，避免中文标题或宿主本地化影响匹配。 */
private fun WebSearchSlot.matches(field: DshSettingField): Boolean {
    val id = (field.path + field.key).joinToString(".").lowercase(Locale.ROOT)
    fun has(vararg hints: String): Boolean = hints.any { id.contains(it) }
    return when (this) {
        WebSearchSlot.Enabled -> has("enabled", "enable", "active", "toggle")
        WebSearchSlot.Engine -> has("engine", "provider", "service", "backend")
        WebSearchSlot.Results -> has("maxresult", "result", "limit", "count", "topk", "size")
        WebSearchSlot.Timeout -> has("timeout", "deadline", "expire")
    }
}

/** DSH 的数字字段写回时保持 JSON number，字符串字段保持字符串。 */
private fun webSearchJsonValue(field: DshSettingField, text: String): JsonElement {
    val trimmed = text.trim()
    if (field.numericType) {
        trimmed.toLongOrNull()?.let { return JsonPrimitive(it) }
        trimmed.toDoubleOrNull()?.let { return JsonPrimitive(it) }
    }
    return JsonPrimitive(trimmed)
}

private val DshSettingField.numericType: Boolean
    get() = type == "number" || type == "integer" || type == "int" ||
        type == "float" || type == "double" || type == "long"

@Composable
private fun WebSearchSlotRow(
    slot: WebSearchSlot,
    field: DshSettingField?,
    writable: Boolean,
    busy: Boolean,
    first: Boolean,
    onChoice: (DshSettingField) -> Unit,
    onText: (DshSettingField) -> Unit,
    onToggle: (DshSettingField, Boolean) -> Unit,
) {
    val chosen = field
    val canToggle = chosen != null && writable && chosen.type == "boolean"
    val canClick = chosen != null && writable && !canToggle && when {
        chosen.type == "enum" -> chosen.choices.isNotEmpty()
        chosen.type == "string" || chosen.numericType -> true
        else -> false
    }
    val click: (() -> Unit)? = when {
        chosen == null || !canClick -> null
        chosen.type == "enum" && chosen.choices.isNotEmpty() -> ({ onChoice(chosen) })
        else -> ({ onText(chosen) })
    }
    ListRow(
        icon = null,
        title = slot.title,
        subtitle = if (chosen == null) "DSH 没有提供这个字段" else chosen.namespace + "." + chosen.key,
        first = first,
        modifier = Modifier.testTag("web-search-" + slot.tag),
        onClick = click,
    ) {
        when {
            chosen == null -> RowValue("未提供")
            chosen.type == "boolean" -> {
                val toggleable = chosen
                RowValue(if (toggleable.booleanValue) "开" else "关")
                Switch(
                    checked = toggleable.booleanValue,
                    enabled = canToggle && !busy,
                    onCheckedChange = { next -> onToggle(toggleable, next) },
                )
            }
            else -> {
                RowValue(dshFieldValue(chosen))
                if (canClick) RowChevron()
            }
        }
    }
}