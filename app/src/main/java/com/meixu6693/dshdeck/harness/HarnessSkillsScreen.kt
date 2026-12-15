package com.meixu6693.dshdeck.harness

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import com.meixu6693.dshdeck.cap.sandbox.WorkspaceKey
import com.meixu6693.dshdeck.core.harness.HarnessSkillFiles
import com.meixu6693.dshdeck.ui.components.EmptyNote
import com.meixu6693.dshdeck.ui.components.FooterNote
import com.meixu6693.dshdeck.ui.components.GroupCard
import com.meixu6693.dshdeck.ui.components.ListRow
import com.meixu6693.dshdeck.ui.components.RowChevron
import com.meixu6693.dshdeck.ui.components.SubPage
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun HarnessSkillsScreen(
    workspace: WorkspaceKey?,
    projectName: String?,
    onBack: () -> Unit,
    onTeach: (WorkspaceKey?) -> Unit,
) {
    val context = LocalContext.current
    val library = remember(context) { HarnessSkillLibrary(context.applicationContext) }
    val runner = rememberCoroutineScope()
    var global by remember(workspace) { mutableStateOf(workspace == null) }
    val destination = workspace.takeUnless { global }
    var names by remember(destination) { mutableStateOf<List<String>?>(null) }
    var selected by remember { mutableStateOf<HarnessSkillLibrary.Installed?>(null) }
    var editing by remember { mutableStateOf<String?>(null) }
    var review by remember { mutableStateOf<HarnessSkillLibrary.Review?>(null) }
    var showBefore by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    val localLabel = projectName ?: stringResource(R.string.harness_skill_conversation)
    val globalLabel = stringResource(R.string.harness_skill_global)
    val loadError = stringResource(R.string.harness_skill_error)
    val saved = stringResource(R.string.harness_skill_saved)

    fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        notice = null
        runner.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                notice = failure.message ?: loadError
            } finally {
                busy = false
            }
        }
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) perform {
            showBefore = false
            review = library.prepareImport(destination, uri)
        }
    }
    LaunchedEffect(destination) {
        try {
            names = library.list(destination)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            names = emptyList()
            notice = failure.message ?: loadError
        }
    }
    DisposableEffect(review) {
        val draft = review
        onDispose { draft?.close() }
    }

    val back: () -> Unit = {
        if (!busy) {
            notice = null
            when {
                review != null -> review = null
                editing != null -> editing = null
                selected != null -> selected = null
                else -> onBack()
            }
        }
    }
    BackHandler(onBack = back)

    val draft = review
    val skill = selected
    val draftText = editing
    when {
        draft != null -> SubPage(stringResource(R.string.harness_skill_review), back, right = {
            TextButton(enabled = !busy && draft.changes.isNotEmpty(), onClick = {
                perform {
                    library.confirm(draft)
                    names = library.list(draft.scope)
                    review = null
                    editing = null
                    selected = null
                    notice = saved
                }
            }, modifier = Modifier.testTag("harness-skill-confirm")) {
                Text(stringResource(R.string.harness_skill_confirm))
            }
        }) {
            notice?.let { FooterNote(it) }
            FooterNote(stringResource(R.string.harness_skill_review_target, draft.skill.name, if (global) globalLabel else localLabel))
            if (draft.changes.isEmpty()) FooterNote(stringResource(R.string.harness_skill_no_changes))
            draft.changes.forEach { change ->
                val operation = when {
                    change.before == null -> R.string.harness_skill_added
                    change.after == null -> R.string.harness_skill_removed
                    else -> R.string.harness_skill_changed
                }
                val modeChanged = change.before != null && change.after != null &&
                    change.before?.executeBits != change.after?.executeBits
                FooterNote(stringResource(operation, change.path) +
                    if (modeChanged) stringResource(R.string.harness_skill_mode_changed) else "")
            }
            val before = draft.before
            if (before != null) {
                Row {
                    FilterChip(selected = showBefore, onClick = { showBefore = true },
                        label = { Text(stringResource(R.string.harness_skill_before)) }, modifier = Modifier.padding(end = 8.dp))
                    FilterChip(selected = !showBefore, onClick = { showBefore = false },
                        label = { Text(stringResource(R.string.harness_skill_draft)) })
                }
            }
            SkillMarkdown(if (showBefore && before != null) before.markdown else draft.after.markdown)
        }
        skill != null && draftText != null -> SubPage(skill.skill.name, back, right = {
            TextButton(enabled = !busy && draftText != skill.contents.markdown, onClick = {
                perform {
                    showBefore = false
                    review = library.prepareEdit(destination, skill, draftText)
                }
            }) { Text(stringResource(R.string.harness_skill_review)) }
        }) {
            notice?.let { FooterNote(it) }
            OutlinedTextField(
                value = draftText,
                onValueChange = { editing = it },
                modifier = Modifier.fillMaxWidth().testTag("harness-skill-edit"),
                label = { Text(HarnessSkillFiles.MANIFEST) },
                minLines = 12,
            )
        }
        skill != null -> SubPage(skill.skill.name, back, right = {
            TextButton(onClick = { editing = skill.contents.markdown }) {
                Text(stringResource(R.string.harness_skill_edit))
            }
        }) {
            notice?.let { FooterNote(it) }
            SkillMarkdown(skill.contents.markdown)
            FooterNote(stringResource(R.string.harness_skill_files))
            Column { skill.contents.entries.keys.forEach { FooterNote(it) } }
        }
        else -> SubPage(stringResource(R.string.harness_skills_title), back, right = {
            TextButton(enabled = !busy, onClick = { importer.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) },
                modifier = Modifier.testTag("harness-skill-import")) {
                Text(stringResource(R.string.harness_skill_import))
            }
        }) {
            if (workspace != null) Row {
                FilterChip(selected = !global, enabled = !busy, onClick = { global = false; notice = null },
                    label = { Text(localLabel) }, modifier = Modifier.padding(end = 8.dp))
                FilterChip(selected = global, enabled = !busy, onClick = { global = true; notice = null },
                    label = { Text(globalLabel) })
            }
            TextButton(enabled = !busy, onClick = { onTeach(destination) }) { Text(stringResource(R.string.teach_title)) }
            val entries = names
            if (busy || entries == null) FooterNote(stringResource(R.string.harness_skill_working))
            notice?.let { FooterNote(it) }
            if (entries?.isEmpty() == true && !busy && notice == null) EmptyNote(stringResource(R.string.harness_skill_empty))
            if (!entries.isNullOrEmpty()) GroupCard {
                entries.forEachIndexed { index, name ->
                    ListRow(DeckIcons.Book, name, first = index == 0, onClick = {
                        perform { selected = library.installed(destination, name) }
                    }) { RowChevron() }
                }
            }
        }
    }
}

@Composable
private fun SkillMarkdown(markdown: String) {
    SelectionContainer {
        Text(markdown, Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
    }
}
