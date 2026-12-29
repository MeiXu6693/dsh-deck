package com.meixu6693.dshdeck.personal.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.core.personal.PersonalTask
import com.meixu6693.dshdeck.personal.displayDetail
import com.meixu6693.dshdeck.personal.displayResult
import com.meixu6693.dshdeck.memory.MemoryRuntime
import com.meixu6693.dshdeck.personal.PersonalPhonePreview
import com.meixu6693.dshdeck.ui.components.ActivitySizedDialog
import com.meixu6693.dshdeck.ui.components.BarIconButton
import com.meixu6693.dshdeck.ui.components.DeckLogo
import com.meixu6693.dshdeck.ui.components.cardSurface
import com.meixu6693.dshdeck.ui.components.floatShadow
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import com.meixu6693.dshdeck.ui.theme.DeckShapes
import com.meixu6693.dshdeck.ui.theme.DeckSpace
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckType
import com.meixu6693.dshdeck.ui.theme.WordmarkWeight
import kotlinx.coroutines.flow.Flow
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import com.meixu6693.dshdeck.chat.ui.copyMessage
import com.meixu6693.dshdeck.memory.ui.MemoryEntries
import com.meixu6693.dshdeck.memory.ui.MemoryMessage
import com.meixu6693.dshdeck.memory.ui.Row
import com.meixu6693.dshdeck.memory.ui.rememberMemoryViewModel
import com.meixu6693.dshdeck.settings.ui.models.Page
import com.meixu6693.dshdeck.skills.ui.SkillsSection
import com.meixu6693.dshdeck.ui.MarkdownModel
import com.meixu6693.dshdeck.ui.MarkdownText

@Composable
internal fun personalStatus(task: PersonalTask): String = stringResource(when (task.status) {
    "running" -> R.string.personal_status_running
    "queued" -> R.string.personal_status_queued
    "needs_you" -> R.string.personal_status_needs_you
    "paused" -> R.string.personal_status_paused
    "finishing" -> R.string.personal_status_finishing
    "completed" -> R.string.personal_status_completed
    "cancelled" -> R.string.personal_status_cancelled
    "partial" -> R.string.personal_status_partial
    else -> R.string.personal_status_incomplete
})

@Composable
internal fun personalDayFormat(): DateTimeFormatter {
    val locale = LocalConfiguration.current.locales[0]
    return remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
}

@Composable
internal fun PersonalReply(text: String, error: Boolean, bubble: Modifier = Modifier) {
    val c = DeckTheme.colors
    val context = LocalContext.current
    Column {
        SelectionContainer {
            MarkdownText(text, DeckType.Body.copy(color = if (error) c.bad else c.ink), bubble)
        }
        IconButton(onClick = { copyMessage(context, MarkdownModel.toPlainText(text).ifBlank { text }) }) {
            Icon(DeckIcons.Copy, stringResource(R.string.chat_copy), Modifier.size(18.dp), tint = c.ink2)
        }
    }
}

internal enum class PersonalProfileTab(val label: Int, val icon: ImageVector) {
    Tasks(R.string.personal_tab_tasks, DeckIcons.Lines),
    Memory(R.string.personal_tab_memory, DeckIcons.Book),
    Skills(R.string.personal_tab_skills, DeckIcons.Spark),
}

@Composable
internal fun PersonalProfileDialog(
    tasks: List<PersonalTask>,
    memoryRuntime: MemoryRuntime,
    onDismiss: () -> Unit,
    onTask: (PersonalTask) -> Unit,
) {
    val c = DeckTheme.colors
    var tab by rememberSaveable { mutableStateOf(PersonalProfileTab.Tasks) }
    val dismiss by rememberUpdatedState(onDismiss)
    var panelBounds by remember { mutableStateOf(Rect.Zero) }
    val corner = 28.dp
    val shape = RoundedCornerShape(corner)
    val density = LocalDensity.current
    val radius = CornerRadius(with(density) { corner.toPx() })
    val maxContentHeight = if (tab == PersonalProfileTab.Tasks) 300.dp else 520.dp
    ActivitySizedDialog(onDismiss, dismissOnClickOutside = false) { safeArea ->
        BoxWithConstraints(
            Modifier.fillMaxSize().pointerInput(radius) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val bounds = panelBounds
                    val panel = RoundRect(bounds, radius)
                    if (bounds == Rect.Zero || panel.contains(down.position)) return@awaitEachGesture
                    down.consume()
                    val up = waitForUpOrCancellation()
                    if (up != null && !panel.contains(up.position)) {
                        up.consume()
                        dismiss()
                    }
                }
            }.then(safeArea)
                .padding(DeckSpace.S12),
            contentAlignment = Alignment.Center,
        ) {
            val compact = maxHeight < 360.dp
            val showTabIcons = maxWidth >= 284.dp && density.fontScale <= 1.6f
            Column(
                Modifier.widthIn(max = 460.dp).fillMaxWidth()
                    .onGloballyPositioned { panelBounds = it.boundsInRoot() }
                    .cardSurface(c, shape).clip(shape).testTag("personal-profile-dialog")
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = DeckSpace.S12, vertical = if (compact) DeckSpace.S12 else DeckSpace.S16),
                verticalArrangement = Arrangement.spacedBy(if (compact) DeckSpace.S8 else DeckSpace.S12),
            ) {
                Box(Modifier.fillMaxWidth()) {
                    if (compact) {
                        Row(
                            Modifier.align(Alignment.Center).padding(horizontal = 40.dp),
                            horizontalArrangement = Arrangement.spacedBy(DeckSpace.S8),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            DeckLogo(36.dp, corner = 18.dp)
                            Text("Deck", style = DeckType.Title.copy(fontWeight = WordmarkWeight), color = c.ink, maxLines = 1)
                        }
                    } else {
                        Column(Modifier.align(Alignment.TopCenter).padding(top = DeckSpace.S4),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            DeckLogo(52.dp, corner = 26.dp)
                            Text("Deck", Modifier.padding(top = DeckSpace.S8), style = DeckType.Title.copy(fontWeight = WordmarkWeight), color = c.ink)
                        }
                    }
                    Box(Modifier.align(Alignment.TopEnd)) {
                        BarIconButton(DeckIcons.Close, stringResource(R.string.personal_close), onDismiss)
                    }
                }
                PersonalProfileTabs(tab, showIcons = showTabIcons, onSelect = { tab = it })
                Box(Modifier.fillMaxWidth().heightIn(min = 136.dp, max = maxContentHeight)) {
                    if (tab == PersonalProfileTab.Tasks) {
                        if (tasks.isEmpty()) {
                            Text(stringResource(R.string.personal_no_tasks), Modifier.align(Alignment.Center), style = DeckType.Body, color = c.ink2)
                        } else {
                            LazyColumn(
                                Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = DeckSpace.S8),
                                verticalArrangement = Arrangement.spacedBy(DeckSpace.S12),
                            ) {
                                items(tasks.asReversed(), key = { it.id }) { task -> PersonalTaskCard(task) { onTask(task) } }
                            }
                        }
                    } else {
                        val model by rememberMemoryViewModel(memoryRuntime)
                        val vm = model
                        if (vm == null) {
                            CircularProgressIndicator(Modifier.align(Alignment.Center).size(24.dp))
                        } else {
                            val ui by vm.ui.collectAsState()
                            key(tab) {
                                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                                    .padding(horizontal = 6.dp, vertical = DeckSpace.S8)) {
                                    if (tab == PersonalProfileTab.Memory) {
                                        MemoryEntries(vm, ui, allowAdd = false)
                                    } else {
                                        SkillsSection(vm, ui.skills, pending = false)
                                        SkillsSection(vm, ui.skills, pending = true)
                                    }
                                }
                            }
                            MemoryMessage(vm, ui.message)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PersonalProfileTabs(selected: PersonalProfileTab, showIcons: Boolean, onSelect: (PersonalProfileTab) -> Unit) {
    val c = DeckTheme.colors
    val labels = PersonalProfileTab.entries.map { stringResource(it.label) }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Long translations at large font scales don't fit three equal slots; stack them instead of clipping or shrinking text.
        val widest = with(density) {
            labels.maxOf { measurer.measure(it, DeckType.Label, maxLines = 1).size.width }.toDp()
        }
        val slot = (maxWidth - 6.dp - 4.dp) / 3
        val stacked = widest + DeckSpace.S4 * 2 + (if (showIcons) 20.dp else 0.dp) > slot
        val item: @Composable (PersonalProfileTab, String, Modifier) -> Unit = { tab, label, modifier ->
            val active = tab == selected
            val ink = if (active) c.ink else c.ink2
            Row(
                modifier.heightIn(min = 42.dp)
                    .then(if (active) Modifier.cardSurface(c, CircleShape) else Modifier)
                    .clip(CircleShape).selectable(selected = active, role = Role.Tab) { onSelect(tab) }
                    .padding(horizontal = DeckSpace.S4),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showIcons) Icon(tab.icon, null, Modifier.size(16.dp), tint = ink)
                Text(label, style = DeckType.Label, color = ink, maxLines = 1)
            }
        }
        if (stacked) {
            Column(
                Modifier.fillMaxWidth().selectableGroup().clip(DeckShapes.Sheet).background(c.fill).padding(3.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                PersonalProfileTab.entries.forEachIndexed { i, tab -> item(tab, labels[i], Modifier.fillMaxWidth()) }
            }
        } else {
            Row(
                Modifier.fillMaxWidth().selectableGroup().clip(CircleShape).background(c.fill).padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                PersonalProfileTab.entries.forEachIndexed { i, tab -> item(tab, labels[i], Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
internal fun PersonalHeader(
    active: List<PersonalTask>,
    phonePreview: Flow<PersonalPhonePreview?>,
    onOpenDrawer: () -> Unit,
    onActivity: () -> Unit,
    onTask: (PersonalTask) -> Unit,
    onOpenPreview: (PersonalPhonePreview) -> Unit,
) {
    val c = DeckTheme.colors
    val latestPreview by phonePreview.collectAsState(initial = null)
    val context = LocalContext.current
    val preview = latestPreview
    val previewTask = active.firstOrNull { it.conversationId == preview?.conversationId }
    val frame = preview?.frame?.takeUnless { previewTask == null || it.isRecycled }
    val previewWidth = frame?.let { minOf(76.dp, 104.dp * (it.width.toFloat() / it.height)) } ?: 0.dp
    Box(Modifier.fillMaxWidth().padding(horizontal = DeckSpace.Page, vertical = 6.dp)) {
        Box(Modifier.align(Alignment.TopStart).padding(top = 4.dp)) {
            BarIconButton(DeckIcons.Menu, stringResource(R.string.personal_open_sidebar), onOpenDrawer)
        }
        Column(Modifier.align(Alignment.TopCenter).widthIn(max = 250.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(DeckSpace.S12),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (frame != null) Spacer(Modifier.width(previewWidth))
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier.size(58.dp).floatShadow(c, CircleShape).background(c.surface, CircleShape)
                            .border(0.5.dp, c.edge, CircleShape).clip(CircleShape).testTag("personal-profile")
                            .clickable(onClickLabel = stringResource(R.string.personal_view_activity), role = Role.Button, onClick = onActivity),
                        contentAlignment = Alignment.Center,
                    ) {
                        DeckLogo(52.dp, corner = 26.dp)
                    }
                    Text("Deck", Modifier.padding(top = 7.dp), style = DeckType.Title.copy(fontWeight = WordmarkWeight), color = c.ink)
                }
                if (frame != null) {
                    Image(
                        remember(frame) { frame.asImageBitmap() },
                        contentDescription = stringResource(R.string.personal_expand_phone),
                        modifier = Modifier.size(previewWidth, previewWidth * (frame.height.toFloat() / frame.width))
                            .border(1.dp, c.ink.copy(alpha = 0.18f), DeckShapes.Tile)
                            .clip(DeckShapes.Tile).testTag("personal-phone-preview")
                            .clickable(role = Role.Button) { onOpenPreview(preview) },
                        contentScale = ContentScale.Fit,
                    )
                }
            }
            val task = previewTask ?: active.firstOrNull()
            if (task != null) {
                val tone = personalTaskTone(task)
                val showAll = active.size > 1 && frame == null
                Row(
                    Modifier.padding(top = DeckSpace.S4).heightIn(min = 32.dp).clip(DeckShapes.Pill)
                        .background(tone.fill).testTag("personal-task-progress")
                        .clickable(role = Role.Button) { if (showAll) onActivity() else onTask(task) }
                        .padding(horizontal = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(tone.icon, null, Modifier.size(14.dp), tint = tone.ink)
                    Text(
                        if (showAll) pluralStringResource(R.plurals.task_active, active.size, active.size) else task.displayDetail(context).ifBlank { task.title },
                        Modifier.weight(1f, fill = false), style = DeckType.Hint, color = tone.ink,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Icon(DeckIcons.Chevron, null, Modifier.size(12.dp), tint = tone.ink)
                }
            }
        }
    }
}

private data class PersonalTaskTone(val icon: ImageVector, val ink: Color, val fill: Color)

private val PersonalTask.iconOnlyStatus: Boolean get() = status == "completed" || status == "failed"

@Composable
private fun personalTaskTone(task: PersonalTask): PersonalTaskTone {
    val c = DeckTheme.colors
    return when (task.status) {
        "completed" -> PersonalTaskTone(DeckIcons.Check, c.ok, c.okSoft)
        "needs_you", "paused", "partial" -> PersonalTaskTone(DeckIcons.Info, c.warn, c.warnSoft)
        "failed" -> PersonalTaskTone(DeckIcons.Info, c.bad, c.badSoft)
        "cancelled" -> PersonalTaskTone(DeckIcons.Stop, c.ink2, c.fill)
        "queued" -> PersonalTaskTone(DeckIcons.Clock, c.ink2, c.fill)
        else -> PersonalTaskTone(DeckIcons.Spark, c.accent, c.accentSoft)
    }
}

@Composable
private fun PersonalTaskIcon(tone: PersonalTaskTone, label: String?) {
    Box(Modifier.size(40.dp).background(tone.fill, DeckShapes.Chip), contentAlignment = Alignment.Center) {
        Icon(tone.icon, label, Modifier.size(19.dp), tint = tone.ink)
    }
}

@Composable
private fun PersonalTaskCard(task: PersonalTask, onClick: () -> Unit) {
    val c = DeckTheme.colors
    val tone = personalTaskTone(task)
    val context = LocalContext.current
    val summary = task.displayResult(context)?.takeIf { it.isNotBlank() } ?: task.displayDetail(context).ifBlank { task.goal }
    val description = remember(summary) { MarkdownModel.toPlainText(summary).lineSequence().firstOrNull().orEmpty() }
    Row(
        Modifier.fillMaxWidth().testTag("personal-task-" + task.id).cardSurface(c).clip(DeckShapes.Card)
            .clickable(onClickLabel = stringResource(R.string.personal_task_details), role = Role.Button, onClick = onClick)
            .padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PersonalTaskIcon(tone, personalStatus(task).takeIf { task.iconOnlyStatus })
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(task.title, style = DeckType.BodyStrong, color = c.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (description.isNotBlank() && description != task.title) {
                Text(description, style = DeckType.Caption, color = c.ink2, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (!task.iconOnlyStatus) Text(personalStatus(task), style = DeckType.Label, color = tone.ink)
        }
        Icon(DeckIcons.Chevron, null, Modifier.size(16.dp), tint = c.ink3)
    }
}
