package com.wangzan101.mika.chat.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.chat.Project
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaShapes
import com.wangzan101.mika.ui.theme.MikaTheme
import com.wangzan101.mika.ui.theme.MikaType

@Composable
internal fun DrawerWorkspaceControl(
    workspace: Project?,
    onPick: () -> Unit,
    onFiles: () -> Unit,
    onActions: () -> Unit,
) {
    val colors = MikaTheme.colors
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
            Icon(if (workspace == null) MikaIcons.Chats else MikaIcons.Folder, null, Modifier.size(17.dp), tint = colors.ink2)
            Text(
                workspace?.name ?: stringResource(R.string.drawer_workspace_all_chats),
                Modifier.weight(1f, fill = false), style = MikaType.Body, color = colors.ink,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Icon(MikaIcons.Chevron, null, Modifier.size(14.dp).rotate(90f), tint = colors.ink3)
        }
        if (workspace != null) {
            IconButton(onFiles, Modifier.testTag("drawer-workspace-files")) {
                Icon(MikaIcons.Doc, stringResource(R.string.harness_workspace_files), tint = colors.ink2)
            }
            IconButton(onActions, Modifier.testTag("drawer-workspace-actions")) {
                Icon(MikaIcons.More, stringResource(R.string.drawer_project_actions), tint = colors.ink2)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DrawerWorkspacePicker(
    workspaces: List<Project>,
    counts: Map<String, Int>,
    selected: String?,
    canCreate: Boolean,
    onPick: (String?) -> Unit,
    onCreate: () -> Unit,
    onSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MikaTheme.colors
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.surface,
        shape = MikaShapes.SheetTop,
    ) {
        Text(
            stringResource(R.string.harness_workspaces), Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            style = MikaType.Title, color = colors.ink,
        )
        LazyColumn(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
            item("all") {
                WorkspaceChoice(MikaIcons.Chats, stringResource(R.string.drawer_workspace_all_chats), selected == null, onClick = { onPick(null) })
            }
            items(workspaces, key = { it.id }) { workspace ->
                WorkspaceChoice(
                    MikaIcons.Folder, workspace.name, workspace.id == selected,
                    subtitle = counts[workspace.id]?.takeIf { it > 0 }?.let { count ->
                        androidx.compose.ui.res.pluralStringResource(R.plurals.drawer_workspace_chat_count, count, count)
                    },
                    onClick = { onPick(workspace.id) },
                )
            }
            item("create") {
                ListRow(
                    MikaIcons.Plus, stringResource(R.string.harness_new_workspace),
                    onClick = onCreate.takeIf { canCreate }, modifier = Modifier.testTag("drawer-new-harness-workspace"),
                )
            }
            item("settings") {
                ListRow(MikaIcons.Gear, stringResource(R.string.drawer_harness_settings), onClick = onSettings)
            }
        }
    }
}

@Composable
private fun WorkspaceChoice(
    icon: ImageVector,
    title: String,
    selected: Boolean,
    subtitle: String? = null,
    onClick: () -> Unit,
) {
    val colors = MikaTheme.colors
    ListRow(
        icon, title, subtitle = subtitle, first = true, titleMaxLines = 1,
        modifier = Modifier.selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
    ) {
        if (selected) Icon(MikaIcons.Check, null, Modifier.size(18.dp), tint = colors.accent)
    }
}
