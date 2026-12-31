package com.meixu6693.dshdeck.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.ui.MarkdownText
import com.meixu6693.dshdeck.ui.theme.DeckShapes
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckType

/** 系统对话框和无障碍浮窗共用内容布局，窗口、返回键和遮罩由各自的宿主管理。 */
@Composable
fun DeckDialog(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    confirmButton: @Composable () -> Unit = {},
    dismissButton: (@Composable () -> Unit)? = null,
    properties: DialogProperties = DialogProperties(),
) {
    Dialog(onDismissRequest = onDismissRequest, properties = properties) {
        DeckDialogPanel(modifier, title, text) {
            dismissButton?.invoke()
            confirmButton()
        }
    }
}

@Composable
internal fun DeckDialogPanel(
    modifier: Modifier = Modifier,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    actions: @Composable () -> Unit,
) {
    val c = DeckTheme.colors
    Surface(
        modifier = modifier.widthIn(max = 380.dp).fillMaxWidth(),
        shape = DeckShapes.Sheet, color = c.surface, contentColor = c.ink, shadowElevation = 8.dp,
    ) {
        Column(Modifier.padding(start = 24.dp, top = 22.dp, end = 24.dp, bottom = 18.dp)) {
            // 长标题和正文一起滚动，操作始终留在底部。
            Column(
                Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (title != null) Box {
                    CompositionLocalProvider(LocalTextStyle provides DeckType.DialogTitle) { title() }
                }
                if (text != null) Box(Modifier.fillMaxWidth()) {
                    CompositionLocalProvider(LocalTextStyle provides DeckType.Body, LocalContentColor provides c.ink) { text() }
                }
            }
            DialogActions(Modifier.padding(top = 14.dp), actions)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DialogActions(modifier: Modifier = Modifier, actions: @Composable () -> Unit) {
    FlowRow(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.End),
    ) { actions() }
}

/** 36dp 的可见按钮，保留至少 48dp 的触控空间。 */
@Composable
internal fun DialogButton(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    kind: ButtonKind = ButtonKind.Primary,
) {
    DeckButton(text, onClick, Modifier.minimumInteractiveComponentSize(), kind, ButtonSize.Medium, enabled)
}

/** 通知型弹窗的正文和回答使用同一套 Markdown 排版，不把原始标记直接交给用户。 */
@Composable
fun DeckNoticeDialog(
    message: String,
    onDismiss: () -> Unit,
    title: String? = null,
    confirmText: String = stringResource(R.string.ok_got_it),
) {
    DeckDialog(
        onDismissRequest = onDismiss,
        title = title?.let { { Text(it) } },
        text = { MarkdownText(message, DeckType.Body.copy(color = DeckTheme.colors.ink2)) },
        confirmButton = { DialogButton(confirmText, onDismiss) },
    )
}
