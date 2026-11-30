package com.meixu6693.dshdeck.harness

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.chat.ConversationSummary
import com.meixu6693.dshdeck.chat.SharedDraft
import com.meixu6693.dshdeck.chat.SharedDraftStore
import com.meixu6693.dshdeck.ui.components.ListRow
import com.meixu6693.dshdeck.ui.components.DeckDialog
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal sealed interface HarnessShareDestination {
    data object New : HarnessShareDestination
    data class Conversation(val id: String) : HarnessShareDestination
}

private const val RECENT_LIMIT = 5

@Composable
internal fun HarnessShareDialog(
    app: DeckApp,
    draft: SharedDraft,
    omitted: Int,
    onDismiss: () -> Unit,
    onSelect: (HarnessShareDestination, String, String?) -> Unit,
) {
    val conversations by produceState(emptyList<ConversationSummary>(), app) {
        value = withContext(Dispatchers.IO) { app.conversations.list() }.let(app.chat::withDrafts)
    }
    val projects by app.chat.projects.collectAsState()
    var workspaceId by rememberSaveable { mutableStateOf(app.chat.ui.value.projectId) }
    var workspaceMenu by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<HarnessShareDestination>(HarnessShareDestination.New) }
    var instructions by rememberSaveable { mutableStateOf("") }
    val colors = DeckTheme.colors

    val scoped = remember(conversations, workspaceId) {
        conversations.asSequence()
            .filter { it.projectId == workspaceId }
            .sortedWith(compareByDescending<ConversationSummary> { it.updatedAt }.thenBy { it.id })
            .take(RECENT_LIMIT)
            .toList()
    }
    val workspaceName = projects.firstOrNull { it.id == workspaceId }?.name
        ?: stringResource(R.string.harness_share_default_workspace)
    val text = listOf(draft.text, instructions.trim()).filter(String::isNotBlank).joinToString("\n\n")
    val withinLimit = text.length <= SharedDraftStore.MAX_TEXT_CHARS
    val destinationExists = when (val destination = selected) {
        HarnessShareDestination.New -> true
        is HarnessShareDestination.Conversation -> scoped.any { it.id == destination.id }
    }

    DeckDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.harness_share_title)) },
        text = {
            Column {
                draft.text.takeIf(String::isNotBlank)?.let {
                    Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (draft.attachments.isNotEmpty()) {
                    Text(draft.attachments.joinToString { it.name }, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (omitted > 0) Text(stringResource(R.string.harness_share_omitted, omitted))

                Box(Modifier.fillMaxWidth()) {
                    ListRow(
                        icon = DeckIcons.Folder,
                        title = stringResource(R.string.harness_share_workspace),
                        detail = workspaceName,
                        first = true,
                        onClick = { workspaceMenu = true },
                        modifier = Modifier.testTag("share-workspace"),
                        trailing = {
                            Icon(
                                DeckIcons.Chevron, null,
                                Modifier.size(14.dp).rotate(90f), tint = colors.ink3,
                            )
                        },
                    )
                    DropdownMenu(expanded = workspaceMenu, onDismissRequest = { workspaceMenu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.harness_share_default_workspace)) },
                            onClick = {
                                workspaceMenu = false
                                workspaceId = null
                                selected = HarnessShareDestination.New
                            },
                        )
                        projects.forEach { project ->
                            DropdownMenuItem(
                                text = { Text(project.name) },
                                onClick = {
                                    workspaceMenu = false
                                    workspaceId = project.id
                                    selected = HarnessShareDestination.New
                                },
                            )
                        }
                    }
                }

                Column(Modifier.fillMaxWidth().heightIn(max = 300.dp).clipToBounds().selectableGroup()) {
                    ShareDestinationRow(
                        label = stringResource(R.string.harness_share_new_session),
                        detail = null,
                        selected = selected == HarnessShareDestination.New,
                        modifier = Modifier.testTag("share-target-new"),
                        onClick = { selected = HarnessShareDestination.New },
                    )
                    scoped.forEach { conversation ->
                        val destination = HarnessShareDestination.Conversation(conversation.id)
                        ShareDestinationRow(
                            label = conversation.title,
                            detail = when {
                                conversation.updatedAt <= 0L -> null
                                else -> DateUtils.getRelativeTimeSpanString(
                                    conversation.updatedAt,
                                    System.currentTimeMillis(),
                                    DateUtils.MINUTE_IN_MILLIS,
                                ).toString()
                            },
                            selected = selected == destination,
                            modifier = Modifier.testTag("share-target-" + conversation.id),
                            onClick = { selected = destination },
                        )
                    }
                    if (scoped.isEmpty()) {
                        Text(
                            stringResource(R.string.harness_share_no_recent),
                            Modifier.padding(horizontal = 4.dp, vertical = 10.dp),
                            style = DeckType.Caption, color = colors.ink3,
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = instructions,
                    onValueChange = { instructions = it.take(SharedDraftStore.MAX_TEXT_CHARS) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.harness_share_instructions)) },
                    isError = !withinLimit,
                    maxLines = 2,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSelect(selected, text, workspaceId) },
                enabled = withinLimit && destinationExists,
            ) { Text(stringResource(R.string.harness_share_add)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun ShareDestinationRow(
    label: String,
    detail: String?,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        modifier.fillMaxWidth()
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected, onClick = null, modifier = Modifier.padding(end = 12.dp))
        Column {
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail != null) {
                Text(detail, style = DeckType.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
