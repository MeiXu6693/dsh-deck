package com.meixu6693.dshdeck.harness

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.ui.components.EmptyNote
import com.meixu6693.dshdeck.ui.components.FooterNote
import com.meixu6693.dshdeck.ui.components.GroupCard
import com.meixu6693.dshdeck.ui.components.ListRow
import com.meixu6693.dshdeck.ui.components.RowChevron
import com.meixu6693.dshdeck.ui.components.RowValue
import com.meixu6693.dshdeck.ui.components.SubPage
import com.meixu6693.dshdeck.ui.components.ValueTone
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject

/**
 * 插件页：按 DSH 自己的插件页那样以“插件包”为单位展示——标题与一行说明来自 DSH 的 meta，
 * 包里逐行的运行状态只在包详情里看。安装/卸载/更新/启停都逐次确认，写后读回。
 */
@Composable
internal fun HarnessManagedPluginsScreen(
    control: suspend () -> HarnessHostControl,
    onBack: () -> Unit,
) {
    val appContext = LocalContext.current.applicationContext
    remember(appContext) { HarnessCatalogCache.attach(appContext) }
    val scope = rememberCoroutineScope()
    val cachedAtLaunch = remember { HarnessCatalogCache.peek(HarnessCatalogCache.PLUGIN_LIST) }
    var catalog by remember { mutableStateOf(cachedAtLaunch?.asPluginCatalog()) }
    var fetchedAt by remember { mutableStateOf(cachedAtLaunch?.fetchedAt) }
    var refreshing by remember { mutableStateOf(false) }
    var cacheNotice by remember { mutableStateOf<String?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<ManagedBundleRow?>(null) }
    var installing by remember { mutableStateOf<ManagedBundleRow?>(null) }
    var manual by remember { mutableStateOf(false) }

    fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        notice = null
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                notice = pluginErrorText(failure.message)
            } finally {
                busy = false
            }
        }
    }

    fun refresh(force: Boolean) {
        refreshing = true
        scope.launch {
            try {
                // 首帧先垫缓存：旧数据也比空白页有用，随后再对一遍宿主。
                val cached = HarnessCatalogCache.cached(HarnessCatalogCache.PLUGIN_LIST)
                if (cached != null && catalog == null) {
                    cached.asPluginCatalog()?.let {
                        catalog = it
                        fetchedAt = cached.fetchedAt
                    }
                }
                val loaded = withTimeout(45_000) {
                    HarnessCatalogCache.load(HarnessCatalogCache.PLUGIN_LIST, force = force) {
                        control().pluginCatalog()
                    }
                }
                val next = loaded.entry.asPluginCatalog()
                    ?: throw IllegalStateException("DSH 插件目录格式无法识别")
                catalog = next
                fetchedAt = loaded.entry.fetchedAt
                loadError = null
                cacheNotice = loaded.failure?.let { "刷新失败，继续显示缓存：${it.message ?: "宿主暂时不可达"}" }
            } catch (timeout: TimeoutCancellationException) {
                if (catalog == null) loadError = "读取 DSH 插件状态超时" else cacheNotice = "刷新超时，继续显示缓存"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val message = failure.message ?: "无法读取插件状态"
                if (catalog == null) loadError = message else cacheNotice = "刷新失败，继续显示缓存：$message"
            } finally {
                refreshing = false
            }
        }
    }

    suspend fun apply(change: PluginChange, what: String) {
        notice = when {
            change.failureCode == "package_manager_unavailable" ->
                "$what：运行时不包含 pnpm，无法执行安装/卸载/更新（${change.packageKind ?: "pnpm-missing"}）"
            !change.ok -> "${what}失败：${change.failureCode ?: change.errorCode ?: change.application}"
            change.restartRequired -> "${what}已保存，重启 DSH 后生效（${change.restartReason ?: "需要重启"}）"
            else -> "${what}已写入 DSH（${change.application}）"
        }
        selected = null
        // 启停/安装/卸载都会改 DSH 的插件状态：清缓存再拉，别让旧目录继续被复用。
        HarnessCatalogCache.invalidate(HarnessCatalogCache.PLUGIN_LIST)
        refresh(force = true)
    }

    LaunchedEffect(Unit) { refresh(force = true) }

    SubPage(
        title = "插件",
        onBack = onBack,
        refreshing = refreshing,
        onRefresh = { refresh(force = true) },
        refreshLabel = fetchedAt?.let { "更新于 ${harnessCatalogAgeLabel(it)}" } ?: if (refreshing) "正在读取…" else null,
    ) {
        val state = catalog
        cacheNotice?.let { FooterNote(it, color = DeckTheme.colors.warn) }
        if (notice != null) {
            Text(notice ?: "", Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                style = DeckType.Caption, color = DeckTheme.colors.ink3)
        }
        when {
            loadError != null -> EmptyNote(loadError ?: "无法读取插件状态")
            state == null -> EmptyNote("正在读取 DSH 插件状态…")
            else -> {
                val installed = state.bundles.filter { bundle ->
                    !bundle.hidden && (bundle.title != null || bundle.optional || bundle.availability == "profile") &&
                        (bundle.installed || bundle.enabled || bundle.availability != "missing")
                }.sortedBy { it.displayTitle() }
                val available = state.bundles.filter { bundle ->
                    !bundle.installed && !bundle.enabled && bundle.availability == "missing" &&
                        bundle.official && bundle.listedByDefault && bundle.errorCode == null && bundle.title != null
                }.sortedBy { it.displayTitle() }

                GroupCard {
                    if (installed.isEmpty()) {
                        EmptyNote("没有可管理的插件包", Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                    }
                    installed.forEachIndexed { index, bundle ->
                        ListRow(
                            icon = null,
                            title = bundle.displayTitle(),
                            subtitle = bundle.displaySubtitle(),
                            first = index == 0,
                            detail = bundle.rowSummary(),
                            onClick = { selected = bundle },
                            trailing = {
                                Switch(
                                    checked = bundle.enabled,
                                    enabled = !busy && bundle.readOnlyReason == null,
                                    onCheckedChange = { next ->
                                        if (!busy) {
                                            perform {
                                                apply(
                                                    HarnessPluginCatalog.setBundleEnabled(control(), bundle.name, next),
                                                    if (next) "启用 ${bundle.displayTitle()}" else "停用 ${bundle.displayTitle()}",
                                                )
                                            }
                                        }
                                    },
                                )
                            },
                        )
                    }
                }

                val bundledIds = state.bundles.flatMap { it.rows }
                    .mapNotNull { it.entryId.takeIf(String::isNotBlank) }
                    .toSet()
                val standalone = state.plugins.filter { row ->
                    row.entryId.isNotBlank() && row.entryId !in bundledIds &&
                        row.title != null && !row.moduleName.startsWith("file:")
                }.sortedBy { it.title ?: it.moduleName }
                if (standalone.isNotEmpty()) {
                    GroupCard {
                        standalone.forEachIndexed { index, row ->
                            ListRow(
                                icon = null,
                                title = row.title ?: row.moduleName,
                                subtitle = row.moduleName,
                                first = index == 0,
                                detail = row.phaseLabel() + (row.readOnlyReason?.let { " · $it" } ?: ""),
                                trailing = {
                                    Switch(
                                        checked = row.enabled,
                                        enabled = !busy && row.readOnlyReason == null,
                                        onCheckedChange = { next ->
                                            if (!busy) {
                                                perform {
                                                    apply(
                                                        HarnessPluginCatalog.setPluginEnabled(control(), row.entryId, next),
                                                        if (next) "启用 ${row.title ?: row.moduleName}" else "停用 ${row.title ?: row.moduleName}",
                                                    )
                                                }
                                            }
                                        },
                                    )
                                },
                            )
                        }
                    }
                }

                if (available.isNotEmpty()) {
                    GroupCard {
                        available.forEachIndexed { index, bundle ->
                            ListRow(
                                icon = null,
                                title = bundle.displayTitle(),
                                subtitle = bundle.displaySubtitle(),
                                first = index == 0,
                                detail = if (bundle.optional) "官方可选插件" else null,
                                onClick = { installing = bundle },
                                trailing = { RowValue("添加", ValueTone.Plain) },
                            )
                        }
                    }
                }

                GroupCard {
                    ListRow(
                        icon = null,
                        title = "手动安装",
                        subtitle = "按 npm 包名或 Git 规格安装，需要逐次确认",
                        first = true,
                        onClick = { manual = true },
                        trailing = { RowChevron() },
                    )
                    ListRow(
                        icon = null,
                        title = "刷新",
                        subtitle = "重新读取 DSH 的插件包与运行状态",
                        onClick = { refresh(force = true) },
                        trailing = { RowChevron() },
                    )
                }
                FooterNote(
                    if (busy || refreshing) "正在与 DSH 插件服务通信…"
                    else "插件包与标题来自 DSH 运行时；展开一个包可以看它包含的插件行。"
                )
            }
        }
    }

    selected?.let { bundle ->
        BundleDetailDialog(
            bundle = bundle,
            busy = busy,
            onDismiss = { selected = null },
            onToggleRow = { row, enabled ->
                perform {
                    apply(
                        HarnessPluginCatalog.setPluginEnabled(control(), row.entryId, enabled),
                        if (enabled) "启用 ${row.title ?: row.moduleName}" else "停用 ${row.title ?: row.moduleName}",
                    )
                }
            },
            onRemove = {
                perform {
                    apply(HarnessPluginCatalog.remove(control(), bundle.name), "卸载 ${bundle.displayTitle()}")
                }
            },
        )
    }

    installing?.let { bundle ->
        ConfirmDialog(
            title = "添加 ${bundle.displayTitle()}",
            message = buildString {
                appendLine(bundle.displaySubtitle())
                appendLine()
                append("安装会运行包管理器的安装脚本并在 profile 中新增依赖，确认前不会安装任何内容。")
            },
            confirm = "确认添加",
            busy = busy,
            onDismiss = { installing = null },
            onConfirm = {
                installing = null
                perform { apply(HarnessPluginCatalog.install(control(), bundle.name), "添加 ${bundle.displayTitle()}") }
            },
        )
    }

    if (manual) {
        InstallPluginDialog(
            busy = busy,
            onDismiss = { manual = false },
            onInstall = { spec ->
                manual = false
                perform { apply(HarnessPluginCatalog.install(control(), spec), "安装 $spec") }
            },
        )
    }
}

/** 插件索引：DSH 插件市场索引的来源与增删，独立于插件包列表。 */
@Composable
internal fun HarnessPluginIndexScreen(
    control: suspend () -> HarnessHostControl,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val appContext = LocalContext.current.applicationContext
    remember(appContext) { HarnessCatalogCache.attach(appContext) }
    val cachedAtLaunch = remember { HarnessCatalogCache.peek(HarnessCatalogCache.PLUGIN_MARKET) }
    var market by remember { mutableStateOf(cachedAtLaunch?.asMarketCatalog()) }
    var fetchedAt by remember { mutableStateOf(cachedAtLaunch?.fetchedAt) }
    var refreshing by remember { mutableStateOf(false) }
    var cacheNotice by remember { mutableStateOf<String?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }

    fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        notice = null
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                notice = pluginErrorText(failure.message)
            } finally {
                busy = false
            }
        }
    }

    fun refresh(force: Boolean) {
        refreshing = true
        scope.launch {
            try {
                val cached = HarnessCatalogCache.cached(HarnessCatalogCache.PLUGIN_MARKET)
                if (cached != null && market == null) {
                    cached.asMarketCatalog()?.let {
                        market = it
                        fetchedAt = cached.fetchedAt
                    }
                }
                val loaded = withTimeout(45_000) {
                    HarnessCatalogCache.load(HarnessCatalogCache.PLUGIN_MARKET, force = force) {
                        control().marketIndexes()
                    }
                }
                market = loaded.entry.asMarketCatalog()
                    ?: throw IllegalStateException("DSH 插件索引格式无法识别")
                fetchedAt = loaded.entry.fetchedAt
                loadError = null
                cacheNotice = loaded.failure?.let { "刷新失败，继续显示缓存：${it.message ?: "宿主暂时不可达"}" }
            } catch (timeout: TimeoutCancellationException) {
                if (market == null) loadError = "读取 DSH 插件索引超时" else cacheNotice = "刷新超时，继续显示缓存"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val message = failure.message ?: "无法读取插件索引"
                if (market == null) loadError = message else cacheNotice = "刷新失败，继续显示缓存：$message"
            } finally {
                refreshing = false
            }
        }
    }

    LaunchedEffect(Unit) { refresh(force = true) }

    SubPage(
        title = "插件索引",
        onBack = onBack,
        refreshing = refreshing,
        onRefresh = { refresh(force = true) },
        refreshLabel = fetchedAt?.let { "更新于 ${harnessCatalogAgeLabel(it)}" } ?: if (refreshing) "正在读取…" else null,
    ) {
        val state = market
        cacheNotice?.let { FooterNote(it, color = DeckTheme.colors.warn) }
        if (notice != null) {
            Text(notice ?: "", Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                style = DeckType.Caption, color = DeckTheme.colors.ink3)
        }
        when {
            loadError != null -> EmptyNote(loadError ?: "无法读取插件索引")
            state == null -> EmptyNote("正在读取 DSH 插件索引…")
            else -> {
                GroupCard {
                    val indexes = state.indexes
                    if (indexes.isEmpty()) {
                        EmptyNote("还没有添加索引源", Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
                    }
                    indexes.forEachIndexed { index, entry ->
                        ListRow(
                            icon = null,
                            title = entry.title ?: entry.url,
                            subtitle = entry.url,
                            first = index == 0,
                            detail = entry.error,
                            detailColor = DeckTheme.colors.bad,
                            trailing = { RowValue(if (entry.error == null) "已添加" else "错误") },
                        )
                    }
                    ListRow(
                        icon = null,
                        title = "添加索引源",
                        subtitle = if (state.shippedNone) "DSH 不内置索引源" else "运行时提供",
                        first = indexes.isEmpty(),
                        onClick = { adding = true },
                        trailing = { RowChevron() },
                    )
                }
                FooterNote("索引是第三方内容：标题、版本与安装来源都由它决定。只添加可信来源。")
            }
        }
    }

    if (adding) {
        AddIndexDialog(
            busy = busy,
            onDismiss = { adding = false },
            onAdd = { url ->
                adding = false
                perform {
                    val current = market?.indexes.orEmpty().map { it.url }
                    val next = try {
                        HarnessPluginCatalog.addIndex(control(), current + url)
                    } catch (failure: Throwable) {
                        // Host restarts and socket closes arrive as different exception types;
                        // all of them must leave a visible reason instead of a silent no-op.
                        val code = (failure as? HarnessControlException)?.code
                            ?: failure.message?.take(120)
                            ?: failure.javaClass.simpleName
                        notice = "宿主没有接受这个索引源（$code）；确认它是有效的索引 JSON，且当前网络可达。"
                        return@perform
                    }
                    HarnessCatalogCache.invalidate(HarnessCatalogCache.PLUGIN_MARKET)
                    market = next
                    fetchedAt = System.currentTimeMillis()
                    notice = if (next.indexes.any { it.url == url }) {
                        "已添加索引源 $url"
                    } else {
                        "宿主没有接受这个索引源；确认它是有效的索引 JSON，且当前网络可达。"
                    }
                    refresh(force = true)
                }
            },
        )
    }
}

private fun ManagedPluginRow.phaseLabel(): String = when (phase) {
    "active" -> "运行中"
    "pending", "loading" -> "启动中"
    "failed" -> "启动失败"
    "unloading" -> "停止中"
    else -> if (enabled) "未运行" else "已停用"
}

private fun ManagedBundleRow.displayTitle(): String = title?.takeIf { it.isNotBlank() } ?: name

private fun ManagedBundleRow.displaySubtitle(): String =
    description?.takeIf { it.isNotBlank() } ?: "包名 $name"

private fun ManagedBundleRow.rowSummary(): String? {
    if (rows.isEmpty()) return null
    val running = rows.count { it.enabled || it.phase == "active" }
    return "$running/${rows.size} 行运行中"
}

@Composable
private fun BundleDetailDialog(
    bundle: ManagedBundleRow,
    busy: Boolean,
    onDismiss: () -> Unit,
    onToggleRow: (ManagedPluginRow, Boolean) -> Unit,
    onRemove: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(bundle.displayTitle()) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                bundle.description?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = DeckType.Caption, color = DeckTheme.colors.ink3)
                }
                Text("包名：${bundle.name}", style = DeckType.Caption, color = DeckTheme.colors.ink3)
                Text(
                    "版本：${bundle.version ?: "未知"} · ${bundle.availabilityLabel()}",
                    style = DeckType.Caption, color = DeckTheme.colors.ink3,
                )
                if (bundle.rows.isEmpty()) {
                    Text("这个包没有声明可单独启停的插件行。", style = DeckType.Caption, color = DeckTheme.colors.ink3)
                } else {
                    Text("插件行", style = DeckType.Title, color = DeckTheme.colors.ink)
                    bundle.rows.take(12).forEach { row ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(row.title ?: row.moduleName, style = DeckType.Body, color = DeckTheme.colors.ink)
                                Text(row.phaseLabel(), style = DeckType.Caption, color = DeckTheme.colors.ink3)
                            }
                            Switch(
                                checked = row.enabled,
                                enabled = !busy && row.readOnlyReason == null && row.entryId.isNotBlank(),
                                onCheckedChange = { next -> onToggleRow(row, next) },
                            )
                        }
                    }
                }
                if (bundle.readOnlyReason != null) {
                    Text("不可停用：${bundle.readOnlyReason}", style = DeckType.Caption, color = DeckTheme.colors.ink3)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("关闭") } },
        dismissButton = if (bundle.removable) {
            { TextButton(onClick = onRemove, enabled = !busy) { Text("卸载") } }
        } else null,
    )
}

private fun ManagedBundleRow.availabilityLabel(): String = when {
    installed -> "已安装"
    availability == "installation" -> "随 DSH 提供"
    availability == "profile" -> "profile 安装"
    availability == "missing" && optional -> "官方可选，未安装"
    availability == "missing" -> "未安装"
    else -> availability ?: "未知"
}

@Composable
private fun ConfirmDialog(
    title: String,
    message: String,
    confirm: String,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = onConfirm, enabled = !busy) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") } },
    )
}

@Composable
private fun InstallPluginDialog(
    busy: Boolean,
    onDismiss: () -> Unit,
    onInstall: (String) -> Unit,
) {
    var spec by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("手动安装插件") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = spec,
                    onValueChange = { spec = it },
                    label = { Text("包名@版本 或 git+https 规格") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "安装会运行包管理器的安装脚本并在 profile 中新增依赖。确认前不会安装任何内容。",
                    style = DeckType.Caption, color = DeckTheme.colors.ink3,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onInstall(spec.trim()) }, enabled = !busy && spec.isNotBlank()) { Text("确认安装") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") } },
    )
}

@Composable
private fun AddIndexDialog(
    busy: Boolean,
    onDismiss: () -> Unit,
    onAdd: (String) -> Unit,
) {
    var url by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("添加索引源") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text("索引 JSON 的 http(s) URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "索引是第三方内容：标题、版本与安装来源都由它决定。添加前请确认来源可信。",
                    style = DeckType.Caption, color = DeckTheme.colors.ink3,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onAdd(url.trim()) }, enabled = !busy && url.isNotBlank()) { Text("添加") } },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") } },
    )
}

private fun HarnessCatalogEntry.asPluginCatalog(): PluginCatalog? =
    (payload as? JsonObject)?.let { runCatching { PluginCatalog.parse(it) }.getOrNull() }

private fun HarnessCatalogEntry.asMarketCatalog(): MarketCatalog? =
    (payload as? JsonObject)?.let { runCatching { MarketCatalog.parse(it) }.getOrNull() }
/**
 * 插件操作失败时给一句话能看懂的原因。原始 pnpm 输出仍在 .plugin-manager/logs 里，
 * 界面只做归类，不把整段 stderr 贴出来。
 */
internal fun pluginErrorText(raw: String?): String {
    val text = raw?.takeIf { it.isNotBlank() } ?: return "操作失败"
    Regex("""No matching version found for (\S+)""").find(text)?.let { match ->
        return "插件依赖里有 registry 上不存在的版本（${match.groupValues[1]}）。更新到最新版 App 后重试。"
    }
    return when {
        text.contains("ERR_PNPM_NO_MATCHING_VERSION") -> "插件依赖里有 registry 上不存在的版本。更新到最新版 App 后重试。"
        text.contains("ERR_PNPM_NOT_FOUND") || text.contains("404") -> "registry 上没有这个包，检查包名或镜像后重试。"
        text.contains("ENOTFOUND") || text.contains("ETIMEDOUT") || text.contains("ECONNREFUSED") ||
            text.contains("socket hang up") -> "网络不可达：检查网络或镜像设置后重试。"
        text.contains("ERR_PNPM") -> "包管理器执行失败，完整日志见插件操作记录。"
        else -> text
    }
}

