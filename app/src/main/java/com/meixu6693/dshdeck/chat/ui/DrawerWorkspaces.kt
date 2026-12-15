package com.meixu6693.dshdeck.chat.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.chat.Project
import com.meixu6693.dshdeck.ui.components.ListRow
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import com.meixu6693.dshdeck.ui.theme.DeckShapes
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckType

@Composable
internal fun DrawerWorkspaceControl(
    workspace: Project?,
    onPick: () -> Unit,
    onFiles: () -> Unit,
    onActions: () -> Unit,
) {
    val colors = DeckTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).clip(NavShape).clickable(role = Role.Button, onClick = onPick)
                .testTag("drawer-workspace-switcher").heightIn(min = 48.dp).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(if (workspace == null) DeckIcons.Chats else DeckIcons.Folder, null, Modifier.size(17.dp), tint = colors.ink2)
            Text(
                workspace?.name ?: stringResource(R.string.drawer_workspace_all_chats),
                Modifier.weight(1f, fill = false), style = DeckType.Body, color = colors.ink,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Icon(DeckIcons.Chevron, null, Modifier.size(14.dp).rotate(90f), tint = colors.ink3)
        }
        if (workspace != null) {
            IconButton(onFiles, Modifier.testTag("drawer-workspace-files")) {
                Icon(DeckIcons.Doc, stringResource(R.string.harness_workspace_files), tint = colors.ink2)
            }
            IconButton(onActions, Modifier.testTag("drawer-workspace-actions")) {
                Icon(DeckIcons.More, stringResource(R.string.drawer_workspace_actions), tint = colors.ink2)
            }
        }
    }
}

/** 切换工作区的弹窗:顶部一段工作区列表,底部新建。工作区那一行长按可以重命名 / 删除。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DrawerWorkspacePicker(
    workspaces: List<Project>,
    counts: Map<String, Int>,
    selected: String?,
    canCreate: Boolean,
    onPick: (String?) -> Unit,
    onCreate: () -> Unit,
    onRenameWorkspace: (Project) -> Unit = {},
    onDeleteWorkspace: (Project) -> Unit = {},
    onDismiss: () -> Unit,
) {
    val colors = DeckTheme.colors
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface,
        shape = DeckShapes.SheetTop,
    ) {
        Text(
            stringResource(R.string.harness_workspaces), Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            style = DeckType.Title, color = colors.ink,
        )
        LazyColumn(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
            item("all") {
                WorkspaceChoice(DeckIcons.Chats, stringResource(R.string.drawer_workspace_all_chats), selected == null, onClick = { onPick(null) })
            }
            items(workspaces, key = { it.id }) { workspace ->
                WorkspaceChoice(
                    DeckIcons.Folder, workspace.name, workspace.id == selected,
                    subtitle = counts[workspace.id]?.takeIf { it > 0 }?.let { count ->
                        androidx.compose.ui.res.pluralStringResource(R.plurals.drawer_workspace_chat_count, count, count)
                    },
                    onClick = { onPick(workspace.id) },
                    onRename = { onRenameWorkspace(workspace) },
                    onDelete = { onDeleteWorkspace(workspace) },
                )
            }
            item("create") {
                ListRow(
                    DeckIcons.Plus, stringResource(R.string.harness_new_workspace),
                    onClick = onCreate.takeIf { canCreate }, modifier = Modifier.testTag("drawer-new-harness-workspace"),
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WorkspaceChoice(
    icon: ImageVector,
    title: String,
    selected: Boolean,
    subtitle: String? = null,
    onClick: () -> Unit,
    /** 长按弹出的重命名 / 删除;为 null 的行(全部对话)没有菜单。 */
    onRename: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
) {
    val colors = DeckTheme.colors
    val haptic = LocalHapticFeedback.current
    var menu by remember { mutableStateOf(false) }
    val manageable = onRename != null || onDelete != null
    Box {
        ListRow(
            icon, title, subtitle = subtitle, first = true, titleMaxLines = 1,
            modifier = if (!manageable) {
                Modifier.selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            } else {
                Modifier
                    .combinedClickable(
                        role = Role.RadioButton,
                        onLongClickLabel = stringResource(R.string.drawer_workspace_actions),
                        onLongClick = {
                            // 和系统里长按一样振一下
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            menu = true
                        },
                        onClick = onClick,
                    )
                    .semantics { this.selected = selected }
            },
        ) {
            if (selected) Icon(DeckIcons.Check, null, Modifier.size(18.dp), tint = colors.accent)
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            onRename?.let { rename ->
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.drawer_workspace_rename)) },
                    leadingIcon = { Icon(DeckIcons.Edit, null) },
                    onClick = { menu = false; rename() },
                )
            }
            onDelete?.let { delete ->
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.drawer_workspace_delete), color = colors.bad) },
                    leadingIcon = { Icon(DeckIcons.Trash, null, tint = colors.bad) },
                    onClick = { menu = false; delete() },
                )
            }
        }
    }
}
