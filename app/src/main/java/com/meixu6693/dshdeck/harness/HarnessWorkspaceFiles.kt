package com.meixu6693.dshdeck.harness

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.cap.sandbox.SandboxDirs
import com.meixu6693.dshdeck.cap.sandbox.WorkspaceKey
import com.meixu6693.dshdeck.chat.Project
import com.meixu6693.dshdeck.ui.components.FooterNote
import com.meixu6693.dshdeck.ui.components.GroupCard
import com.meixu6693.dshdeck.ui.components.ListRow
import com.meixu6693.dshdeck.ui.components.PageScaffold
import com.meixu6693.dshdeck.ui.components.RowChevron
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import com.meixu6693.dshdeck.ui.theme.DeckType
import com.meixu6693.dshdeck.core.workspace.FdStat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class WorkspaceEntry(val name: String, val directory: Boolean)
private data class FilePreview(val text: String, val clipped: Boolean)

@Composable
internal fun HarnessWorkspaceFiles(project: Project, onBack: () -> Unit) {
    val context = LocalContext.current
    val dirs = remember(context) { SandboxDirs(context) }
    val root = remember(dirs, project.id) { dirs.workspace(WorkspaceKey.Project(project.id)) }
    var folder by rememberSaveable(project.id) { mutableStateOf("") }
    var file by rememberSaveable(project.id) { mutableStateOf<String?>(null) }
    val back = {
        when {
            file != null -> file = null
            folder.isNotEmpty() -> folder = folder.substringBeforeLast('/', "")
            else -> onBack()
        }
    }
    BackHandler(onBack = back)
    val previewFile = file
    if (previewFile != null) {
        val preview by produceState<Result<FilePreview>?>(null, root, previewFile) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    dirs.gate.openRead(root, previewFile).use { input ->
                        val count = input.size.coerceAtMost(PREVIEW_BYTES.toLong()).toInt()
                        val bytes = input.read(0, count)
                        require(0.toByte() !in bytes)
                        FilePreview(bytes.decodeToString(), input.size > PREVIEW_BYTES)
                    }
                }
            }
        }
        PageScaffold(previewFile.substringAfterLast('/'), back) {
            preview?.fold(onSuccess = { content ->
                GroupCard {
                    SelectionContainer {
                        Text(content.text, Modifier.padding(16.dp), style = DeckType.Body)
                    }
                }
                if (content.clipped) FooterNote(stringResource(R.string.harness_workspace_file_truncated))
            }, onFailure = {
                FooterNote(stringResource(R.string.harness_workspace_file_preview_error))
            })
        }
        return
    }
    val listing by produceState<Result<List<WorkspaceEntry>>?>(null, root, folder) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                dirs.gate.entries(root, folder).asSequence().filterNot { (name, _) -> name.startsWith('.') }
                    .mapNotNull { (name, kind) ->
                        when (kind) {
                            FdStat.Kind.DIR -> WorkspaceEntry(name, true)
                            FdStat.Kind.FILE -> WorkspaceEntry(name, false)
                            else -> null
                        }
                    }.sortedWith(compareByDescending<WorkspaceEntry> { it.directory }.thenBy { it.name }).toList()
            }
        }
    }
    PageScaffold(folder.substringAfterLast('/').ifEmpty { project.name }, back) {
        listing?.fold(onSuccess = { entries ->
            if (entries.isEmpty()) FooterNote(stringResource(R.string.harness_workspace_files_empty))
            else GroupCard {
                entries.forEachIndexed { index, entry ->
                    ListRow(if (entry.directory) DeckIcons.Folder else DeckIcons.Doc, entry.name, first = index == 0,
                        onClick = {
                            val child = relative(folder, entry.name)
                            if (entry.directory) folder = child else file = child
                        },
                    ) { RowChevron() }
                }
            }
        }, onFailure = {
            FooterNote(stringResource(R.string.harness_workspace_files_error))
        })
    }
}

private fun relative(parent: String, name: String) = if (parent.isEmpty()) name else "$parent/$name"
private const val PREVIEW_BYTES = 64 * 1024
