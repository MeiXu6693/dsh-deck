package com.meixu6693.dshdeck.harness

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.ui.components.EmptyNote
import com.meixu6693.dshdeck.ui.components.FooterNote
import com.meixu6693.dshdeck.ui.components.GroupCard
import com.meixu6693.dshdeck.ui.components.ListRow
import com.meixu6693.dshdeck.ui.components.DeckTextField
import com.meixu6693.dshdeck.ui.components.RowChevron
import com.meixu6693.dshdeck.ui.components.RowValue
import com.meixu6693.dshdeck.ui.components.SubPage
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * DSH settings 目录页：网页搜索、调参、会话日志三处入口共用这一页，只是过滤关键词不同。
 *
 * 所有行都来自 DSH 自己的 `settings/catalog`：namespace、字段 key/path、标题、类型、当前值、
 * 是否 secret 以及可选值都由 DSH 给出；Deck 只负责过滤、展示与把编辑写回 `settings/write-path`。
 * 写完重新拉一次目录，避免拿旧 revision 继续写。宿主不可达或超时时给明确空态和重试，不崩溃。
 */
@Composable
internal fun HarnessDshSettingsScreen(
    control: suspend () -> HarnessHostControl,
    title: String,
    keywords: List<String>,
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
    var choiceFor by remember { mutableStateOf<DshSettingField?>(null) }
    var editFor by remember { mutableStateOf<DshSettingField?>(null) }
    var epoch by remember { mutableIntStateOf(0) }
    val unreachable = stringResource(R.string.hsettings_dsh_unreachable)
    val failed = stringResource(R.string.hsettings_write_failed)
    val saved = stringResource(R.string.hsettings_dsh_saved)
    val conflict = stringResource(R.string.hsettings_dsh_conflict)
    val readonly = stringResource(R.string.hsettings_dsh_readonly)
    val source = stringResource(R.string.hsettings_dsh_source)

    suspend fun refreshCatalog() {
        refreshError = null
        loadError = null
        refreshing = true
        try {
            // 先垫缓存：磁盘里的旧目录也能立刻渲染，接着后台再对一遍宿主。
            val cached = HarnessCatalogCache.cached(HarnessCatalogCache.SETTINGS_CATALOG)
            if (cached != null) {
                cached.asDshSettingsCatalog()?.let { parsed ->
                    if (catalog == null) catalog = parsed
                    if (fetchedAt == null) fetchedAt = cached.fetchedAt
                }
            }
            val loaded = withTimeout(45_000) {
                HarnessCatalogCache.load(
                    key = HarnessCatalogCache.SETTINGS_CATALOG,
                    force = true,
                ) { control().settingsCatalog() }
            }
            val parsed = loaded.entry.asDshSettingsCatalog()
                ?: throw IllegalStateException(unreachable)
            catalog = parsed
            fetchedAt = loaded.entry.fetchedAt
            loaded.failure?.let { refreshError = "刷新失败，继续显示缓存：" + harnessFailureText(it, unreachable) }
        } catch (timeout: TimeoutCancellationException) {
            if (catalog == null) loadError = unreachable else refreshError = "刷新超时，继续显示缓存"
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            val message = harnessFailureText(failure, unreachable)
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
                // 目录里的 revision 已经变了：清掉设置目录缓存，重拉后再写。
                HarnessCatalogCache.invalidate(HarnessCatalogCache.SETTINGS_CATALOG)
                notice = saved
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: HarnessControlException) {
                notice = if (failure.code == "settings_conflict") conflict
                    else failure.message?.takeIf { it.isNotBlank() } ?: failed
            } catch (failure: Exception) {
                notice = if (failure is java.io.IOException) unreachable
                    else failure.message?.takeIf { it.isNotBlank() } ?: failed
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
            title = title,
            onBack = onBack,
            refreshing = refreshing,
            onRefresh = { epoch++ },
            refreshLabel = fetchedAt?.let { "更新于 ${harnessCatalogAgeLabel(it)}" } ?: if (refreshing) "正在读取…" else null,
        ) {
            val state = catalog
            when {
                loadError != null -> {
                    EmptyNote(loadError ?: unreachable)
                    TextButton(
                        onClick = { epoch++ },
                        modifier = Modifier.testTag("dsh-settings-retry"),
                    ) { Text(stringResource(R.string.hsettings_dsh_retry)) }
                }
                state == null -> EmptyNote(stringResource(R.string.hsettings_dsh_loading))
                else -> {
                    refreshError?.let { FooterNote(it, color = DeckTheme.colors.warn) }
                    val rows = state.fields.filter { it.matches(keywords) }
                    if (rows.isEmpty()) {
                        EmptyNote(stringResource(R.string.hsettings_dsh_empty))
                        val namespaces = state.namespaces.sorted()
                        if (namespaces.isNotEmpty()) {
                            FooterNote(stringResource(R.string.hsettings_dsh_namespaces, namespaces.joinToString("、")))
                        }
                    } else {
                        rows.groupBy { it.namespace }.toSortedMap().forEach { (_, fields) ->
                            GroupCard {
                                fields.forEachIndexed { index, field ->
                                    DshSettingRow(
                                        field = field,
                                        writable = state.writable,
                                        first = index == 0,
                                        onChoice = { choiceFor = field },
                                        onText = { editFor = field },
                                        onToggle = { next ->
                                            write(field, JsonPrimitive(next))
                                        },
                                    )
                                }
                            }
                        }
                    }
                    if (!state.writable) FooterNote(readonly)
                    notice?.let { FooterNote(it) }
                    FooterNote(source)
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
                write(field, JsonPrimitive(text))
            },
        )
    }
}

@Composable
internal fun DshSettingRow(
    field: DshSettingField,
    writable: Boolean,
    first: Boolean,
    onChoice: () -> Unit,
    onText: () -> Unit,
    onToggle: (Boolean) -> Unit,
) {
    val editable = writable && field.writableType
    val value = dshFieldValue(field)
    ListRow(
        icon = null,
        title = field.label,
        subtitle = if (field.title != null) "${field.namespace}.${field.key}" else null,
        first = first,
        modifier = Modifier.testTag("dsh-setting-${field.namespace}.${field.key}"),
        onClick = when {
            !editable -> null
            field.type == "boolean" -> null
            field.type == "enum" && field.choices.isNotEmpty() -> onChoice
            else -> onText
        },
    ) {
        if (field.type == "boolean" && editable) {
            RowValue(value)
            Switch(checked = field.booleanValue, onCheckedChange = onToggle)
        } else {
            RowValue(value)
            if (editable) RowChevron()
        }
    }
}

@Composable
internal fun dshFieldValue(field: DshSettingField): String = when {
    field.secret -> stringResource(if (field.set) R.string.hsettings_dsh_set else R.string.hsettings_dsh_unset)
    field.type == "boolean" -> stringResource(
        if (field.booleanValue) R.string.hsettings_state_on else R.string.hsettings_state_off
    )
    field.type == "enum" -> field.valueText?.takeIf { it.isNotEmpty() }
        ?: stringResource(R.string.hsettings_dsh_unset)
    field.type == "array" -> stringResource(R.string.hsettings_dsh_list)
    field.type == "object" -> stringResource(R.string.hsettings_dsh_object)
    !field.valueText.isNullOrEmpty() -> field.valueText!!
    else -> stringResource(R.string.hsettings_dsh_unset)
}

@Composable
internal fun DshSettingTextEditor(
    field: DshSettingField,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var draft by remember(field) { mutableStateOf(field.valueText.orEmpty()) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(field.label) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "${field.namespace}.${field.key}",
                    style = DeckType.Caption,
                    color = DeckTheme.colors.ink3,
                )
                DeckTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(field.key) },
                    singleLine = true,
                )
                if (field.secret) {
                    Text(
                        stringResource(R.string.hsettings_dsh_secret_note),
                        style = DeckType.Caption,
                        color = DeckTheme.colors.ink3,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(draft.trim()) }, enabled = !busy) {
                Text(stringResource(R.string.hsettings_dsh_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

// ---------------------------------------------------------------------------
// DSH settings catalog projections

/** 一个 DSH settings 字段：path 是写回时的完整路径，secret 字段的值永远为空。 */
internal data class DshSettingField(
    val namespace: String,
    val revision: Int,
    val key: String,
    val path: List<String>,
    val title: String?,
    val type: String,
    val valueText: String?,
    val secret: Boolean,
    val set: Boolean,
    val choices: List<DshSettingChoice>,
) {
    val label: String get() = title?.takeIf { it.isNotBlank() } ?: key

    /** 只把 DSH 明确标成 enum/string/boolean 的字段做可编辑，其余只读展示。 */
    val writableType: Boolean get() = type == "enum" || type == "string" || type == "boolean"

    val booleanValue: Boolean get() = valueText == "true"

    /** 关键词命中 namespace、字段 key 或 title 任意一处即可。 */
    fun matches(keywords: List<String>): Boolean {
        if (keywords.isEmpty()) return true
        val ns = namespace.lowercase()
        val name = key.lowercase()
        val caption = title?.lowercase()
        return keywords.any { keyword ->
            val needle = keyword.trim().lowercase()
            needle.isNotEmpty() && (
                ns.contains(needle) || name.contains(needle) || caption?.contains(needle) == true
            )
        }
    }

    companion object {
        fun parse(namespace: String, revision: Int, json: JsonObject): DshSettingField? {
            val key = json.wireString("key")?.takeIf { it.isNotBlank() } ?: return null
            val path = json.wireStrings("path").ifEmpty { key.split(".") }
                .filter { it.isNotEmpty() }
            if (path.isEmpty()) return null
            val raw = json["value"]
            val valueText = (raw as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull
            return DshSettingField(
                namespace = namespace,
                revision = revision,
                key = key,
                path = path,
                title = json.wireString("title")?.takeIf { it.isNotBlank() },
                type = json.wireString("type")?.lowercase() ?: "unknown",
                valueText = valueText,
                secret = json.wireBoolean("secret"),
                set = json.wireBoolean("set"),
                choices = (json["choices"] as? JsonArray)?.mapNotNull { element ->
                    val primitive = element as? JsonPrimitive ?: return@mapNotNull null
                    val text = primitive.contentOrNull ?: return@mapNotNull null
                    DshSettingChoice(text, primitive)
                }.orEmpty(),
            )
        }
    }
}

/** enum 的一个可选值；element 保留原始 JSON 类型，写回时不再二次转换。 */
internal data class DshSettingChoice(val value: String, val element: JsonElement)

/** `settings/catalog` 的解析结果：整体是否可写，加上扁平化的字段列表。 */
internal data class DshSettingsCatalog(
    val writable: Boolean,
    val fields: List<DshSettingField>,
    val namespaces: List<String> = emptyList(),
) {
    companion object {
        suspend fun load(control: HarnessHostControl): DshSettingsCatalog = parse(control.settingsCatalog())

        fun parse(json: JsonObject): DshSettingsCatalog {
            val namespaces = (json["namespaces"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
            val fields = namespaces.flatMap { namespace ->
                val name = namespace.wireString("namespace")?.takeIf { it.isNotBlank() }
                    ?: return@flatMap emptyList()
                val revision = namespace.wireInt("revision") ?: 0
                (namespace["fields"] as? JsonArray)
                    ?.mapNotNull { it as? JsonObject }
                    ?.mapNotNull { DshSettingField.parse(name, revision, it) }
                    .orEmpty()
            }
            val names = namespaces.mapNotNull { entry ->
                entry.wireString("namespace")?.takeIf { it.isNotBlank() }
            }
            return DshSettingsCatalog(json.wireBoolean("writable"), fields, names)
        }
    }
}

/** 缓存里的 JSON 还原成设置目录；结构不符时返回 null，让页面退回“没有缓存”。 */
internal fun HarnessCatalogEntry.asDshSettingsCatalog(): DshSettingsCatalog? =
    (payload as? JsonObject)?.let { runCatching { DshSettingsCatalog.parse(it) }.getOrNull() }

/** 把宿主/IO 失败翻成页面能展示的一句话；没有信息时统一退回不可达提示。 */
internal fun harnessFailureText(failure: Throwable, unreachable: String): String = when {
    failure is java.io.IOException -> unreachable
    failure.message.isNullOrBlank() -> unreachable
    else -> failure.message!!.trim()
}