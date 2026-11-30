package com.meixu6693.dshdeck.harness

import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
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
import kotlinx.coroutines.launch

/**
 * 服务商目录：DSH 实际注册/可配置的模型路由、默认模型、账号状态与连接测试。
 *
 * 自包含页面：只要求一个能拿到宿主控制通道的 [control]（由调用方提供当前会话的 host），
 * 其余状态全部来自 DSH，不读写原生预设。
 */
@Composable
internal fun HarnessManagedProvidersScreen(
    control: suspend () -> HarnessHostControl,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var catalog by remember { mutableStateOf<ProviderCatalog?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<ProviderRoute?>(null) }
    var adding by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }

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
                notice = failure.message ?: "操作失败"
            } finally {
                busy = false
            }
        }
    }

    fun reload() {
        perform {
            try {
                catalog = HarnessProviderCatalog.load(control())
                loadError = null
            } catch (failure: Exception) {
                loadError = failure.message ?: "无法读取服务商目录"
            }
        }
    }

    LaunchedEffect(Unit) { reload() }
    BackHandler(enabled = detail != null || adding || picking) {
        detail = null
        adding = false
        picking = false
    }

    val state = catalog
    SubPage(title = "服务商", onBack = onBack) {
        when {
            loadError != null -> EmptyNote(loadError ?: "无法读取服务商目录")
            state == null -> EmptyNote("正在读取 DSH 服务商目录…")
            else -> {
                if (notice != null) {
                    Text(notice ?: "", Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        style = DeckType.Body, color = DeckTheme.colors.bad)
                }
                GroupCard {
                    val current = state.default
                    ListRow(
                        icon = null,
                        title = "默认模型",
                        subtitle = current?.provider ?: "未设置",
                        first = true,
                        onClick = { picking = true },
                        trailing = {
                            RowValue(current?.model ?: "未设置")
                            RowChevron()
                        },
                    )
                }
                GroupCard {
                    val routes = state.routes.filter { it.usable }
                    if (routes.isEmpty()) {
                        EmptyNote("DSH 没有可用于 Android 的服务商路由")
                    } else {
                        routes.forEachIndexed { index, route ->
                            ListRow(
                                icon = null,
                                title = route.name,
                                subtitle = route.baseURL ?: route.settingsNs.ifEmpty { "内置路由" },
                                first = index == 0,
                                detail = route.detailLine(),
                                detailColor = if (route.active) DeckTheme.colors.ok else DeckTheme.colors.ink3,
                                onClick = { detail = route },
                                trailing = { RowValue(route.statusText(), route.statusTone()) },
                            )
                        }
                    }
                }
                GroupCard {
                    ListRow(
                        icon = null,
                        title = "添加服务商",
                        subtitle = "从 DSH 目录选择尚未配置的路由",
                        first = true,
                        onClick = { adding = true },
                        trailing = { RowChevron() },
                    )
                }
                FooterNote(if (busy) "正在写入 DSH 配置…" else "目录与账号状态来自 DSH 运行时；密钥只写入凭据服务，不显示值。")
            }
        }
    }

    val active = detail
    if (active != null) {
        ProviderDetailDialog(
            route = active,
            busy = busy,
            onDismiss = { detail = null },
            onSaveCredential = { key ->
                perform {
                    control().setProviderCredential(active.id, key, active.credentialRef)
                    detail = HarnessProviderCatalog.load(control()).route(active.id)
                    catalog = HarnessProviderCatalog.load(control())
                    notice = "已保存 ${active.credentialRef ?: "账号"} 的凭据状态"
                }
            },
            onTest = { model -> perform {
                val result = ProviderTestResult.parse(control().testProvider(active.id, model))
                notice = if (result.ok) "连接成功（${result.latencyMs} ms）" else "连接失败：${result.errorCode} ${result.errorMessage.orEmpty()}"
            } },
            onDefault = { model ->
                perform {
                    control().setDefaultProvider(active.id, model)
                    catalog = HarnessProviderCatalog.load(control())
                    notice = "默认模型已切换为 ${active.id} / $model"
                }
            },
            onRemove = {
                perform {
                    control().removeProvider(active.id, catalog?.revisions?.get(active.settingsNs))
                    catalog = HarnessProviderCatalog.load(control())
                    detail = null
                }
            },
        )
    }

    if (adding) {
        AddProviderDialog(
            routes = state?.routes.orEmpty().filter { !it.routeConfigured && it.usable },
            exclusions = state?.excluded.orEmpty(),
            revisions = state?.revisions.orEmpty(),
            busy = busy,
            onDismiss = { adding = false },
            onAdd = { route, key, model ->
                perform {
                    control().addProvider(
                        route.id,
                        apiKey = key.takeIf { it.isNotBlank() },
                        model = model.takeIf { it.isNotBlank() } ?: route.models.firstOrNull()?.id,
                        revision = state?.revisions?.get(route.settingsNs.ifEmpty { "llm-pi-ai" }),
                        setDefault = state?.default == null,
                    )
                    catalog = HarnessProviderCatalog.load(control())
                    adding = false
                    notice = "已添加 ${route.name}"
                }
            },
        )
    }

    if (picking) {
        DefaultModelDialog(
            catalog = state,
            onDismiss = { picking = false },
            onPick = { route, model ->
                perform {
                    control().setDefaultProvider(route.id, model)
                    catalog = HarnessProviderCatalog.load(control())
                    picking = false
                    notice = "默认模型：${route.id} / $model"
                }
            },
        )
    }
}

private fun ProviderRoute.statusText(): String = when {
    active && configured -> "已连接"
    active -> "路由已注册"
    routeConfigured -> "待启用"
    else -> "未配置"
}

private fun ProviderRoute.statusTone(): ValueTone = when {
    active && configured -> ValueTone.Ok
    active || routeConfigured -> ValueTone.Warn
    else -> ValueTone.Plain
}

private fun ProviderRoute.detailLine(): String = when {
    error != null -> error
    credential != null -> if (credential.configured) "账号已配置" else "未配置账号"
    authKind == "native" -> "环境变量认证"
    else -> "无账号要求"
}

@Composable
private fun ProviderDetailDialog(
    route: ProviderRoute,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSaveCredential: (String) -> Unit,
    onTest: (String) -> Unit,
    onDefault: (String) -> Unit,
    onRemove: () -> Unit,
) {
    var key by remember(route.id) { mutableStateOf("") }
    val model = route.models.firstOrNull()?.id.orEmpty()
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(route.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("路由：${route.id}", style = DeckType.Caption, color = DeckTheme.colors.ink3)
                Text("配置：${route.settingsNs.ifEmpty { "内置" }}", style = DeckType.Caption, color = DeckTheme.colors.ink3)
                Text(
                    "账号：${route.credentialRef ?: "无"} / ${if (route.credential?.configured == true) "已配置" else "未配置"}",
                    style = DeckType.Caption, color = DeckTheme.colors.ink3,
                )
                route.models.firstOrNull()?.let { Text("模型：${it.id}", style = DeckType.Caption, color = DeckTheme.colors.ink3) }
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it },
                    label = { Text("API Key（只写入凭据服务）") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { if (key.isNotBlank()) onSaveCredential(key) }, enabled = !busy && key.isNotBlank()) { Text("保存密钥") }
                    TextButton(onClick = { if (model.isNotEmpty()) onTest(model) }, enabled = !busy && model.isNotEmpty()) { Text("连接测试") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { if (model.isNotEmpty()) onDefault(model) }, enabled = !busy && model.isNotEmpty()) { Text("设为默认") }
                    TextButton(onClick = onRemove, enabled = !busy && route.removable) { Text("移除") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("关闭") } },
    )
}

@Composable
private fun AddProviderDialog(
    routes: List<ProviderRoute>,
    exclusions: List<ProviderExclusion>,
    revisions: Map<String, Int>,
    busy: Boolean,
    onDismiss: () -> Unit,
    onAdd: (ProviderRoute, String, String) -> Unit,
) {
    var selected by remember { mutableStateOf<ProviderRoute?>(null) }
    var key by remember { mutableStateOf("") }
    var model by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("添加服务商") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (routes.isEmpty()) {
                    Text("没有可添加的路由", style = DeckType.Body, color = DeckTheme.colors.ink3)
                } else {
                    Text("选择一个路由（共 ${routes.size} 条可配置）", style = DeckType.Caption, color = DeckTheme.colors.ink3)
                    routes.take(40).forEach { route ->
                        ListRow(
                            icon = null,
                            title = route.name,
                            subtitle = route.baseURL ?: route.settingsNs,
                            onClick = { selected = route },
                            trailing = {
                                Text(
                                    if (selected?.id == route.id) "已选" else "",
                                    style = DeckType.Caption,
                                    color = DeckTheme.colors.accent,
                                )
                            },
                        )
                    }
                    OutlinedTextField(
                        value = key,
                        onValueChange = { key = it },
                        label = { Text("API Key（可留空稍后填写）") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = model,
                        onValueChange = { model = it },
                        label = { Text("默认模型 ID（可留空）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (exclusions.isNotEmpty()) {
                        Text(
                            "Android 不可用：${exclusions.joinToString { it.id }}",
                            style = DeckType.Caption, color = DeckTheme.colors.ink3,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { selected?.let { onAdd(it, key, model) } },
                enabled = !busy && selected != null,
            ) { Text("确认添加") }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") } },
    )
}

@Composable
private fun DefaultModelDialog(
    catalog: ProviderCatalog?,
    onDismiss: () -> Unit,
    onPick: (ProviderRoute, String) -> Unit,
) {
    val current = catalog?.default
    val routes = catalog?.routes.orEmpty().filter { it.usable && it.active && it.models.isNotEmpty() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("切换默认模型") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (routes.isEmpty()) Text("没有可用模型", style = DeckType.Body, color = DeckTheme.colors.ink3)
                routes.forEach { route ->
                    Text(route.name, style = DeckType.Caption, color = DeckTheme.colors.ink3,
                        modifier = Modifier.padding(top = 6.dp))
                    route.models.forEach { model ->
                        ListRow(
                            icon = null,
                            title = model.name,
                            subtitle = if (model.name != model.id) model.id else null,
                            onClick = { onPick(route, model.id) },
                            trailing = {
                                if (current?.provider == route.id && current.model == model.id) {
                                    RowValue("当前", ValueTone.Ok)
                                }
                            },
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}
