package com.meixu6693.dshdeck.harness

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.ui.components.EmptyNote
import com.meixu6693.dshdeck.ui.components.FooterNote
import com.meixu6693.dshdeck.ui.components.GroupCard
import com.meixu6693.dshdeck.ui.components.GroupLabel
import com.meixu6693.dshdeck.ui.components.ListRow
import com.meixu6693.dshdeck.ui.components.DeckDialog
import com.meixu6693.dshdeck.ui.components.DeckTextField
import com.meixu6693.dshdeck.ui.components.SubPage
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckType
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/**
 * 「密钥与凭据」页：分组显示 DSH 知道的凭据，只展示是否已设置和来源。
 *
 * 值只能经密码框单向写入 DSH：页面从不回显、不预填、不写日志；[设置]/[更换]
 * 打开输入弹层，[清除] 先二次确认。数据全部来自 [HarnessCredentialsRepository]。
 */
@Composable
internal fun HarnessCredentialsScreen(
    control: suspend () -> HarnessHostControl,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf<CredentialsSnapshot?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var editorFor by remember { mutableStateOf<CredentialRow?>(null) }
    var confirmFor by remember { mutableStateOf<CredentialRow?>(null) }
    var epoch by remember { mutableIntStateOf(0) }
    val unreachable = "无法连接 DSH 宿主"
    val failed = "操作失败"

    suspend fun load() {
        loadError = null
        try {
            snapshot = withTimeout(45_000) { HarnessCredentialsRepository.load(control()) }
        } catch (timeout: TimeoutCancellationException) {
            snapshot = null
            loadError = unreachable
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            snapshot = null
            loadError = when {
                failure is IOException -> unreachable
                failure.message.isNullOrBlank() -> "无法读取 DSH 凭据"
                else -> failure.message
            }
        }
    }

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
                notice = failure.message?.takeIf { it.isNotBlank() } ?: failed
            } finally {
                busy = false
                epoch++
            }
        }
    }

    LaunchedEffect(epoch) { load() }

    BackHandler(enabled = editorFor != null || confirmFor != null) {
        editorFor = null
        confirmFor = null
    }

    SubPage(title = "密钥与凭据", onBack = onBack) {
        val state = snapshot
        when {
            loadError != null -> {
                EmptyNote(loadError ?: unreachable)
                TextButton(
                    onClick = { epoch++ },
                    modifier = Modifier.testTag("credentials-retry"),
                ) { Text("重试") }
            }
            state == null -> EmptyNote("正在读取 DSH 凭据状态…")
            state.rows.isEmpty() -> {
                EmptyNote("DSH 没有可显示的密钥或凭据")
                state.problems.forEach { FooterNote(it) }
            }
            else -> {
                state.groups().forEach { (scopeGroup, rows) ->
                    GroupLabel(scopeGroup.label)
                    GroupCard {
                        rows.forEachIndexed { index, row ->
                            CredentialListRow(
                                row = row,
                                first = index == 0,
                                busy = busy,
                                onEdit = { editorFor = row },
                                onClear = { confirmFor = row },
                            )
                        }
                    }
                }
                state.problems.forEach { FooterNote(it) }
                notice?.let { FooterNote(it, color = DeckTheme.colors.bad) }
                FooterNote("状态来自 DSH 凭据服务；这里只显示是否已设置和来源，不读取、不回显真实值。")
                if (busy) FooterNote("正在写入 DSH…")
            }
        }
    }

    editorFor?.let { row ->
        CredentialEditorDialog(
            row = row,
            busy = busy,
            onDismiss = { if (!busy) editorFor = null },
            onSave = { value ->
                editorFor = null
                perform {
                    HarnessCredentialsRepository.set(control(), row, value)
                    notice = if (row.configured) "已更换「${row.name}」" else "已保存「${row.name}」"
                }
            },
        )
    }

    confirmFor?.let { row ->
        CredentialClearDialog(
            row = row,
            busy = busy,
            onDismiss = { if (!busy) confirmFor = null },
            onConfirm = {
                confirmFor = null
                perform {
                    HarnessCredentialsRepository.clear(control(), row)
                    notice = "已清除「${row.name}」"
                }
            },
        )
    }
}

@Composable
private fun CredentialListRow(
    row: CredentialRow,
    first: Boolean,
    busy: Boolean,
    onEdit: () -> Unit,
    onClear: () -> Unit,
) {
    val status = if (row.configured) "已设置" else "未设置"
    val source = row.source?.let { "来源 $it" } ?: row.secretField?.let { "DSH 设置项" }
    ListRow(
        icon = null,
        title = row.name,
        subtitle = row.detail ?: row.ref,
        first = first,
        titleMaxLines = 1,
        detail = listOfNotNull(status, source, if (row.writable) null else "只读").joinToString(" · "),
        detailColor = if (row.configured) DeckTheme.colors.ink3 else DeckTheme.colors.warn,
        modifier = Modifier.testTag("credential-${row.key}"),
        onClick = if (row.writable) onEdit else null,
        trailing = {
            if (row.writable) {
                TextButton(onClick = onEdit, enabled = !busy) {
                    Text(if (row.configured) "更换" else "设置")
                }
                if (row.configured) {
                    TextButton(onClick = onClear, enabled = !busy) { Text("清除") }
                }
            }
        },
    )
}

@Composable
private fun CredentialEditorDialog(
    row: CredentialRow,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    // 起始值永远是空串：DSH 不回传密钥，这里也绝不预填上次输入。
    var draft by remember(row.key) { mutableStateOf("") }
    DeckDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(if (row.configured) "更换密钥" else "设置密钥") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(row.name, style = DeckType.Body, color = DeckTheme.colors.ink)
                row.detail?.let { Text(it, style = DeckType.Caption, color = DeckTheme.colors.ink3) }
                DeckTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("密钥") },
                    placeholder = { Text("粘贴或输入密钥") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                )
                Text(
                    if (row.secretField != null) {
                        "保存后会写入 DSH 设置项；页面不会回显这个值。"
                    } else {
                        "保存后只写入 DSH 凭据服务；页面和日志都不会回显这个值。"
                    },
                    style = DeckType.Caption,
                    color = DeckTheme.colors.ink3,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(draft) }, enabled = !busy && draft.isNotBlank()) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") }
        },
    )
}

@Composable
private fun CredentialClearDialog(
    row: CredentialRow,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    DeckDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("清除密钥？") },
        text = {
            Text(
                "将清除「${row.name}」在 DSH 里的凭据。清除后依赖它的功能需要重新设置。",
                style = DeckType.Body,
                color = DeckTheme.colors.ink2,
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !busy) { Text("清除") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") }
        },
    )
}
