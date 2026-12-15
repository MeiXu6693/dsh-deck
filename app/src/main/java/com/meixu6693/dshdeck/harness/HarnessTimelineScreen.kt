package com.meixu6693.dshdeck.harness

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.ui.components.BarIconButton
import com.meixu6693.dshdeck.ui.components.CapabilityTag
import com.meixu6693.dshdeck.ui.components.EmptyNote
import com.meixu6693.dshdeck.ui.components.DeckCard
import com.meixu6693.dshdeck.ui.components.DeckDialog
import com.meixu6693.dshdeck.ui.components.PageBackground
import com.meixu6693.dshdeck.ui.components.SegmentedControl
import com.meixu6693.dshdeck.ui.components.TagTone
import com.meixu6693.dshdeck.ui.components.TopBar
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import com.meixu6693.dshdeck.ui.theme.DeckShapes
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import com.meixu6693.dshdeck.ui.theme.DeckType
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * DSH 会话的原生时间线页：顶栏 + 任务树 / 报告两个分段，总进度固定在列表上方，长列表逐行懒加载。
 *
 * 数据只走宿主控制口 [HarnessHostControl.timelineView]（由宿主插件提供）：
 * `{ view: { trees[], activeTreeId, reports[], annotations[], error } }`。
 * 这里用 [JsonObject] 手动取值：字段缺失、类型变化都按空处理，单个坏节点不会让整页失败。
 * 骨架参考 `task/ui/RunTimelineScreen.kt`，但不用 SubPage 的 verticalScroll，长列表全部交给 LazyColumn。
 */
private const val TimelineLoadTimeoutMs = 45_000L
private const val TimelineDefaultExpandedDepth = 2
private const val TimelineMaxIndentDepth = 6
private val TimelineStampFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")

@Composable
internal fun HarnessTimelineScreen(
    control: suspend () -> HarnessHostControl,
    sessionId: String,
    onBack: () -> Unit,
) {
    var reload by remember { mutableIntStateOf(0) }
    var ui by remember { mutableStateOf<TimelineUi>(TimelineUi.Loading) }
    var tab by rememberSaveable { mutableStateOf(TimelineTab.Tasks.ordinal) }
    var selectedTask by remember { mutableStateOf<TimelineTask?>(null) }
    val expanded = remember { mutableStateMapOf<String, Boolean>() }
    val loading = ui is TimelineUi.Loading

    LaunchedEffect(sessionId, reload) {
        ui = TimelineUi.Loading
        ui = loadTimeline(control, sessionId)
    }
    LaunchedEffect(sessionId) { expanded.clear() }

    BackHandler(enabled = selectedTask == null, onBack = onBack)

    PageBackground {
        Column(Modifier.fillMaxSize().navigationBarsPadding()) {
            TopBar(
                title = "时间线",
                left = DeckIcons.Back,
                onLeft = onBack,
                leftLabel = stringResource(R.string.back),
                right = {
                    BarIconButton(
                        icon = DeckIcons.Refresh,
                        label = "刷新",
                        enabled = !loading,
                        onClick = { if (!loading) reload++ },
                    )
                },
            )
            SegmentedControl(
                options = listOf("任务树", "报告"),
                selected = tab,
                onSelect = { tab = it },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                tags = listOf("timeline-tab-tasks", "timeline-tab-reports"),
            )
            when (val state = ui) {
                TimelineUi.Loading -> StateNote("正在读取时间线…", Modifier.weight(1f))
                is TimelineUi.Failed -> StateNote(
                    text = state.message,
                    modifier = Modifier.weight(1f),
                    detail = state.detail,
                    tone = DeckTheme.colors.bad,
                    onRetry = { reload++ },
                )
                is TimelineUi.Empty -> StateNote(
                    text = state.message,
                    modifier = Modifier.weight(1f),
                    detail = state.detail,
                    onRetry = { reload++ },
                )
                is TimelineUi.Ready -> ReadyBody(
                    view = state.view,
                    tab = tab,
                    expanded = expanded,
                    onOpenTask = { selectedTask = it },
                )
            }
        }
    }

    selectedTask?.let { task ->
        TaskDetailDialog(task = task, onDismiss = { selectedTask = null })
    }
}

/** 正常态：总进度固定，任务树 / 报告逐行进 LazyColumn。 */
@Composable
private fun ColumnScope.ReadyBody(
    view: TimelineView,
    tab: Int,
    expanded: MutableMap<String, Boolean>,
    onOpenTask: (TimelineTask) -> Unit,
) {
    if (tab == TimelineTab.Tasks.ordinal) {
        val progress = progressOf(activeTasks(view))
        if (progress.taskCount > 0) {
            OverallProgressCard(
                progress = progress,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 6.dp),
            )
        }
    }

    val expandedSnapshot = expanded.toMap()
    val entries = remember(view, tab, expandedSnapshot) {
        buildTimelineEntries(view, tab, expandedSnapshot)
    }
    if (entries.isEmpty()) {
        StateNote(
            text = if (tab == TimelineTab.Tasks.ordinal) "任务树还是空的。" else "还没有报告。",
            modifier = Modifier.weight(1f),
            onRetry = null,
        )
        return
    }
    LazyColumn(
        modifier = Modifier.weight(1f).fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 16.dp),
    ) {
        items(entries, key = { it.key }) { entry ->
            when (entry) {
                is TimelineEntry.Notice -> NoticeCard(entry.message)
                is TimelineEntry.TreeHeader -> TreeHeaderRow(entry.tree, entry.active)
                is TimelineEntry.TreeEmpty -> EmptyNote(
                    "这棵树还没有任务。",
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                )
                is TimelineEntry.TaskLine -> TaskCard(
                    row = entry.row,
                    onOpen = { onOpenTask(entry.row.task) },
                    onToggle = entry.row.toggleKey?.let { key ->
                        { expanded[key] = !(expanded[key] ?: false) }
                    },
                )
                is TimelineEntry.ReportGroup -> ReportGroupHeader(entry.levelKey, entry.label)
                is TimelineEntry.ReportLine -> ReportCard(entry.report)
                TimelineEntry.AnnotationHeader -> ReportGroupHeader("", "标注")
                is TimelineEntry.AnnotationLine -> AnnotationRow(entry.text)
            }
        }
    }
}

@Composable
private fun StateNote(
    text: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    tone: Color = Color.Unspecified,
    onRetry: (() -> Unit)? = null,
) {
    val c = DeckTheme.colors
    val color = if (tone == Color.Unspecified) c.ink3 else tone
    Column(
        modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(text, style = DeckType.Body, color = color, textAlign = TextAlign.Center)
        if (!detail.isNullOrBlank()) {
            Text(detail, style = DeckType.Caption, color = c.ink3, textAlign = TextAlign.Center)
        }
        if (onRetry != null) {
            TextButton(onClick = onRetry, modifier = Modifier.testTag("timeline-retry")) { Text("重试") }
        }
    }
}

@Composable
private fun OverallProgressCard(progress: TimelineProgress, modifier: Modifier = Modifier) {
    val c = DeckTheme.colors
    DeckCard(modifier) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("总进度", style = DeckType.Label, color = c.ink3, modifier = Modifier.weight(1f))
                Text("${progress.percent}%", style = DeckType.BodyStrong, color = c.ink)
            }
            Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(c.fill)) {
                if (progress.fraction > 0f) {
                    Box(Modifier.fillMaxWidth(progress.fraction).fillMaxHeight().background(c.accent, CircleShape))
                }
            }
            Text("完成 ${progress.doneTasks} / ${progress.taskCount} 项", style = DeckType.Hint, color = c.ink3)
        }
    }
}

@Composable
private fun TreeHeaderRow(tree: TimelineTree, active: Boolean) {
    val c = DeckTheme.colors
    Column(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                tree.title.ifBlank { "任务树" },
                style = DeckType.Label,
                color = c.ink3,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (active) CapabilityTag("当前", TagTone.Accent)
        }
        val subtitle = listOfNotNull(
            tree.description?.takeIf { it.isNotBlank() },
            tree.createdAt?.let { "创建于 $it" },
        ).joinToString(" · ")
        if (subtitle.isNotEmpty()) {
            Text(subtitle, Modifier.padding(top = 2.dp), style = DeckType.Hint, color = c.ink3)
        }
    }
}

@Composable
private fun TaskCard(row: TaskRow, onOpen: () -> Unit, onToggle: (() -> Unit)?) {
    val c = DeckTheme.colors
    val task = row.task
    val indent = (row.depth.coerceAtMost(TimelineMaxIndentDepth) * 12).dp
    DeckCard(Modifier.padding(start = indent, bottom = 6.dp)) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StatusDot(taskState(task))
            Text(
                task.title,
                Modifier.weight(1f),
                style = DeckType.Body,
                color = c.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            PriorityBadge(task.priority)
            CompletionBadge(task)
            if (onToggle != null) {
                ExpandBadge(expanded = row.expandedNow, hidden = row.hiddenCount, onClick = onToggle)
            }
        }
    }
}

@Composable
private fun ExpandBadge(expanded: Boolean, hidden: Int, onClick: () -> Unit) {
    val c = DeckTheme.colors
    val label = if (expanded) "−" else "+$hidden"
    Box(
        Modifier
            .clip(DeckShapes.Pill)
            .clickable(onClick = onClick)
            .background(c.fill)
            .padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Text(label, style = DeckType.Micro.copy(fontWeight = FontWeight.Medium), color = c.accent, maxLines = 1)
    }
}

@Composable
private fun StatusDot(state: TaskState) {
    val c = DeckTheme.colors
    when (state) {
        TaskState.Done -> Box(
            Modifier.size(18.dp).background(c.okSoft, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(DeckIcons.Check, contentDescription = null, modifier = Modifier.size(12.dp), tint = c.ok)
        }
        TaskState.Pending -> Box(Modifier.size(11.dp).border(1.5.dp, c.ink3, CircleShape))
        else -> {
            val dot = when (state) {
                TaskState.Active -> c.accent
                TaskState.Blocked -> c.warnSolid
                else -> c.bad
            }
            val halo = when (state) {
                TaskState.Active -> c.accentSoft
                TaskState.Blocked -> c.warnSoft
                else -> c.badSoft
            }
            Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(18.dp).background(halo, CircleShape))
                Box(Modifier.size(9.dp).background(dot, CircleShape))
            }
        }
    }
}

@Composable
private fun PriorityBadge(priority: String?) {
    val value = normalizePriority(priority) ?: return
    val c = DeckTheme.colors
    val background: Color
    val foreground: Color
    when (value) {
        "P0" -> { background = c.badSoft; foreground = c.bad }
        "P1" -> { background = c.warnSoft; foreground = c.warn }
        "P2" -> { background = c.accentSoft; foreground = c.accent }
        else -> { background = c.greySoft; foreground = c.ink2 }
    }
    Text(
        value,
        Modifier.background(background, DeckShapes.Tile).padding(horizontal = 5.dp, vertical = 1.dp),
        style = DeckType.Micro.copy(fontWeight = FontWeight.SemiBold),
        color = foreground,
        maxLines = 1,
    )
}

@Composable
private fun CompletionBadge(task: TimelineTask) {
    val c = DeckTheme.colors
    val hasCount = task.total > 0
    val doneStatus = isDoneStatus(task.status)
    if (!hasCount && !doneStatus) return
    val completed = if (hasCount) task.completed.coerceIn(0, task.total) else 0
    val label = if (hasCount) "$completed/${task.total}" else "完成"
    val complete = if (hasCount) completed >= task.total else doneStatus
    Text(
        label,
        Modifier.background(
            if (complete) c.okSoft else c.fill,
            DeckShapes.Pill,
        ).padding(horizontal = 7.dp, vertical = 1.dp),
        style = DeckType.Micro,
        color = if (complete) c.ok else c.ink3,
        maxLines = 1,
    )
}

@Composable
private fun NoticeCard(message: String) {
    val c = DeckTheme.colors
    DeckCard(Modifier.padding(bottom = 6.dp)) {
        Text(
            message,
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            style = DeckType.Caption,
            color = c.bad,
        )
    }
}

@Composable
private fun ReportGroupHeader(level: String, label: String) {
    val c = DeckTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(Modifier.size(8.dp).background(levelColor(level), CircleShape))
        Text(label, style = DeckType.Label, color = c.ink3)
    }
}

@Composable
private fun levelColor(level: String): Color {
    val c = DeckTheme.colors
    return when (level.trim().lowercase()) {
        "error", "fatal", "critical", "err" -> c.bad
        "warn", "warning" -> c.warnSolid
        "info", "information", "notice", "log" -> c.accent
        else -> c.ink3
    }
}

@Composable
private fun ReportCard(report: TimelineReport) {
    val c = DeckTheme.colors
    DeckCard(Modifier.padding(bottom = 8.dp)) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            reportTimeRange(report)?.let { range ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.size(8.dp).background(levelColor(report.level), CircleShape))
                    Text(range, style = DeckType.Caption, color = c.ink3)
                }
            }
            BulletSection("进度", report.progress, c.ink2)
            BulletSection("不确定", report.uncertainties, c.warn)
            BulletSection("需要你", report.userActions, c.accent)
            if (report.progress.isEmpty() && report.uncertainties.isEmpty() && report.userActions.isEmpty()) {
                Text("没有摘要内容。", style = DeckType.Caption, color = c.ink3)
            }
        }
    }
}

@Composable
private fun BulletSection(label: String, lines: List<String>, color: Color) {
    val c = DeckTheme.colors
    val visible = lines.filter { it.isNotBlank() }
    if (visible.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = DeckType.Label, color = c.ink3)
        visible.forEach { line ->
            Text("· $line", style = DeckType.Caption, color = color)
        }
    }
}

@Composable
private fun AnnotationRow(text: String) {
    val c = DeckTheme.colors
    DeckCard(Modifier.padding(bottom = 6.dp)) {
        Text(
            "· $text",
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            style = DeckType.Caption,
            color = c.ink2,
        )
    }
}

@Composable
private fun TaskDetailDialog(task: TimelineTask, onDismiss: () -> Unit) {
    val c = DeckTheme.colors
    val state = taskState(task)
    val hasNote = !task.note.isNullOrBlank()
    val hasDetails = !task.details.isNullOrBlank()
    val hasHistory = task.history.any { it.isNotBlank() }
    DeckDialog(
        onDismissRequest = onDismiss,
        title = { Text(task.title) },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    StatusDot(state)
                    Text(statusLabel(task.status), style = DeckType.Caption, color = c.ink2)
                    PriorityBadge(task.priority)
                    if (task.total > 0) {
                        Text("完成 ${task.completed} / ${task.total}", style = DeckType.Caption, color = c.ink3)
                    }
                }
                if (task.weight != 1.0) {
                    Text("权重 ${formatWeight(task.weight)}", style = DeckType.Hint, color = c.ink3)
                }
                task.parentId?.let { parent ->
                    Text("父任务 $parent", style = DeckType.Hint, color = c.ink3)
                }
                if (hasNote) DetailSection("备注", listOfNotNull(task.note))
                if (hasDetails) DetailSection("详情", listOfNotNull(task.details))
                if (hasHistory) DetailSection("历史", task.history.filter { it.isNotBlank() })
                if (!hasNote && !hasDetails && !hasHistory) {
                    Text("没有更多说明。", style = DeckType.Caption, color = c.ink3)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}

@Composable
private fun DetailSection(title: String, lines: List<String>) {
    val c = DeckTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(title, style = DeckType.Label, color = c.ink3)
        lines.filter { it.isNotBlank() }.forEach { line ->
            Text(line, style = DeckType.Caption, color = c.ink2)
        }
    }
}

// ---------------------------------------------------------------------------
// Entries (LazyColumn 的逐行模型；每条都有稳定且唯一的 key)

private sealed interface TimelineEntry {
    val key: String

    data class Notice(val message: String) : TimelineEntry {
        override val key: String = "timeline/notice"
    }

    data class TreeHeader(val tree: TimelineTree, val active: Boolean, val ordinal: Int) : TimelineEntry {
        override val key: String = "timeline/tree/$ordinal/header"
    }

    data class TreeEmpty(val ordinal: Int) : TimelineEntry {
        override val key: String = "timeline/tree/$ordinal/empty"
    }

    data class TaskLine(val treeOrdinal: Int, val row: TaskRow) : TimelineEntry {
        override val key: String = "timeline/tree/$treeOrdinal/task/${row.task.id}/${row.ordinal}"
    }

    data class ReportGroup(val levelKey: String, val label: String, val ordinal: Int) : TimelineEntry {
        override val key: String = "timeline/reports/group/$ordinal"
    }

    data class ReportLine(val report: TimelineReport, val ordinal: Int) : TimelineEntry {
        override val key: String = "timeline/reports/$ordinal/${report.id}"
    }

    object AnnotationHeader : TimelineEntry {
        override val key: String = "timeline/annotations/header"
    }

    data class AnnotationLine(val text: String, val index: Int) : TimelineEntry {
        override val key: String = "timeline/annotations/$index"
    }
}

private data class TaskRow(
    val task: TimelineTask,
    val depth: Int,
    val ordinal: Int,
    val expandedNow: Boolean,
    val hiddenCount: Int,
    val toggleKey: String?,
)

private enum class TimelineTab { Tasks, Reports }

private enum class TaskState { Done, Active, Blocked, Failed, Pending }

private sealed interface TimelineUi {
    object Loading : TimelineUi
    data class Empty(val message: String, val detail: String?) : TimelineUi
    data class Failed(val message: String, val detail: String?) : TimelineUi
    data class Ready(val view: TimelineView) : TimelineUi
}

private data class TimelineView(
    val trees: List<TimelineTree>,
    val activeTreeId: String?,
    val reports: List<TimelineReport>,
    val annotations: List<String>,
    val error: String?,
)

private data class TimelineTree(
    val id: String,
    val title: String,
    val description: String?,
    val createdAt: String?,
    val tasks: List<TimelineTask>,
)

private data class TimelineTask(
    val id: String,
    val parentId: String?,
    val title: String,
    val note: String?,
    val details: String?,
    val status: String,
    val priority: String?,
    val completed: Int,
    val total: Int,
    val weight: Double,
    val history: List<String>,
    val children: List<TimelineTask> = emptyList(),
)

private data class TimelineReport(
    val id: String,
    val level: String,
    val start: String?,
    val end: String?,
    val progress: List<String>,
    val uncertainties: List<String>,
    val userActions: List<String>,
)

private data class TimelineProgress(
    val percent: Int,
    val doneTasks: Int,
    val taskCount: Int,
    val fraction: Float,
)

private fun buildTimelineEntries(
    view: TimelineView,
    tab: Int,
    expanded: Map<String, Boolean>,
): List<TimelineEntry> {
    val entries = ArrayList<TimelineEntry>()
    view.error?.let { entries += TimelineEntry.Notice(it) }
    if (tab == TimelineTab.Tasks.ordinal) {
        view.trees.forEachIndexed { treeIndex, tree ->
            entries += TimelineEntry.TreeHeader(tree, active = tree.id == view.activeTreeId, ordinal = treeIndex)
            if (tree.tasks.isEmpty()) {
                entries += TimelineEntry.TreeEmpty(treeIndex)
            } else {
                flattenTasks(tree.tasks, expanded, "tree$treeIndex/").forEach { row ->
                    entries += TimelineEntry.TaskLine(treeOrdinal = treeIndex, row = row)
                }
            }
        }
    } else {
        var groupOrdinal = 0
        var reportOrdinal = 0
        view.reports.groupBy { reportLevelKey(it.level) }.forEach { (levelKey, reports) ->
            entries += TimelineEntry.ReportGroup(
                levelKey = levelKey,
                label = levelLabel(reports.first().level),
                ordinal = groupOrdinal++,
            )
            reports.forEach { report ->
                entries += TimelineEntry.ReportLine(report = report, ordinal = reportOrdinal++)
            }
        }
        if (view.annotations.isNotEmpty()) {
            entries += TimelineEntry.AnnotationHeader
            view.annotations.forEachIndexed { index, annotation ->
                entries += TimelineEntry.AnnotationLine(text = annotation, index = index)
            }
        }
    }
    return entries
}

private fun flattenTasks(
    tasks: List<TimelineTask>,
    expanded: Map<String, Boolean>,
    keyPrefix: String,
): List<TaskRow> {
    val rows = ArrayList<TaskRow>()
    var ordinal = 0
    fun visit(list: List<TimelineTask>, depth: Int) {
        list.forEach { task ->
            val hasChildren = task.children.isNotEmpty()
            val open = depth < TimelineDefaultExpandedDepth || expanded[keyPrefix + task.id] == true
            rows += TaskRow(
                task = task,
                depth = depth,
                ordinal = ordinal++,
                expandedNow = hasChildren && open,
                hiddenCount = if (hasChildren && !open) task.children.size else 0,
                toggleKey = if (hasChildren && depth >= TimelineDefaultExpandedDepth) keyPrefix + task.id else null,
            )
            if (hasChildren && open) visit(task.children, depth + 1)
        }
    }
    visit(tasks, 0)
    return rows
}

private fun activeTasks(view: TimelineView): List<TimelineTask> {
    val active = view.trees.firstOrNull { it.id == view.activeTreeId } ?: view.trees.firstOrNull()
    return active?.tasks.orEmpty()
}

private fun progressOf(tasks: List<TimelineTask>): TimelineProgress {
    var weightedDone = 0.0
    var weightedTotal = 0.0
    var doneTasks = 0
    var taskCount = 0
    fun visit(list: List<TimelineTask>) {
        list.forEach { task ->
            taskCount++
            weightedTotal += task.weight
            val ratio = when {
                task.total > 0 -> (task.completed.toFloat() / task.total.toFloat()).coerceIn(0f, 1f)
                isDoneStatus(task.status) -> 1f
                else -> 0f
            }
            if (ratio >= 1f) doneTasks++
            weightedDone += task.weight * ratio
            visit(task.children)
        }
    }
    visit(tasks)
    val fraction = if (weightedTotal > 0.0) (weightedDone / weightedTotal).toFloat().coerceIn(0f, 1f) else 0f
    return TimelineProgress(
        percent = (fraction * 100f).roundToInt(),
        doneTasks = doneTasks,
        taskCount = taskCount,
        fraction = fraction,
    )
}

private val TimelineDoneStatuses = setOf(
    "done", "completed", "complete", "success", "succeeded", "finished", "closed", "merged",
)
private val TimelineActiveStatuses = setOf(
    "in_progress", "in-progress", "active", "running", "doing", "started", "working", "review",
)
private val TimelineBlockedStatuses = setOf("blocked", "waiting", "paused", "hold", "on_hold", "deferred")
private val TimelineFailedStatuses = setOf("failed", "error", "cancelled", "canceled", "aborted")
private val TimelinePendingStatuses = setOf("pending", "todo", "queued", "not_started", "open", "new", "backlog")

private fun isDoneStatus(status: String): Boolean = status.trim().lowercase() in TimelineDoneStatuses

private fun taskState(task: TimelineTask): TaskState {
    val status = task.status.trim().lowercase()
    return when {
        status in TimelineDoneStatuses -> TaskState.Done
        status in TimelineActiveStatuses -> TaskState.Active
        status in TimelineBlockedStatuses -> TaskState.Blocked
        status in TimelineFailedStatuses -> TaskState.Failed
        task.total > 0 && task.completed >= task.total -> TaskState.Done
        else -> TaskState.Pending
    }
}

private fun statusLabel(status: String): String {
    val value = status.trim().lowercase()
    return when {
        value in TimelineDoneStatuses -> "已完成"
        value in TimelineActiveStatuses -> "进行中"
        value in TimelineBlockedStatuses -> "受阻"
        value in TimelineFailedStatuses -> "失败"
        value in TimelinePendingStatuses -> "待开始"
        value.isEmpty() -> "未标记"
        else -> status.trim()
    }
}

private val TimelinePriorityPattern = Regex("^P[0-3]$")

private fun normalizePriority(priority: String?): String? {
    val value = priority?.trim()?.uppercase() ?: return null
    if (value.isEmpty()) return null
    if (TimelinePriorityPattern.matches(value)) return value
    val number = value.toIntOrNull() ?: return null
    return if (number in 0..3) "P$number" else null
}

private fun formatWeight(value: Double): String {
    val rounded = value.toLong()
    return if (value == rounded.toDouble()) rounded.toString() else String.format(java.util.Locale.US, "%.1f", value)
}

private fun reportTimeRange(report: TimelineReport): String? {
    val start = report.start
    val end = report.end
    if (start == null && end == null) return null
    return "${start ?: "—"} — ${end ?: "至今"}"
}

private fun reportLevelKey(level: String): String = level.trim().lowercase().ifEmpty { "other" }

private fun levelLabel(level: String): String {
    val key = reportLevelKey(level)
    return when (key) {
        "other" -> "报告"
        "error", "fatal", "critical", "err" -> "错误"
        "warn", "warning" -> "警告"
        "info", "information", "notice", "log" -> "信息"
        "debug", "trace" -> "调试"
        else -> level.trim().ifEmpty { "报告" }
    }
}

// ---------------------------------------------------------------------------
// 宿主取值：契约是 { view: { trees[], activeTreeId, reports[], annotations[], error } }

private suspend fun loadTimeline(
    control: suspend () -> HarnessHostControl,
    sessionId: String,
): TimelineUi = try {
    val payload = withTimeout(TimelineLoadTimeoutMs) { control().timelineView(sessionId) }
    val view = parseTimelineView(payload)
    when {
        view.trees.isEmpty() -> TimelineUi.Empty(
            message = "没有可显示的任务树。",
            detail = view.error ?: "如果 DSH 时间线插件尚未启用，这里会是空的。",
        )
        view.trees.all { it.tasks.isEmpty() } -> TimelineUi.Empty(
            message = "任务树里还没有任务。",
            detail = view.error,
        )
        else -> TimelineUi.Ready(view)
    }
} catch (timeout: TimeoutCancellationException) {
    TimelineUi.Failed(
        message = "读取时间线超时。",
        detail = "DSH 宿主暂时没有响应，请稍后重试。",
    )
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: Exception) {
    TimelineUi.Failed(
        message = "无法连接 DSH 宿主。",
        detail = failure.message?.takeIf { it.isNotBlank() },
    )
}

private fun parseTimelineView(payload: JsonElement): TimelineView {
    val root = when (payload) {
        is JsonObject -> payload["view"] as? JsonObject ?: payload
        else -> JsonObject(emptyMap())
    }
    return TimelineView(
        trees = root["trees"].asObjectList().mapNotNull { it.toTimelineTree() },
        activeTreeId = root.text("activeTreeId"),
        reports = root["reports"].asObjectList().mapNotNull { it.toTimelineReport() },
        annotations = root["annotations"].asTextLines(),
        error = root["error"].asErrorText(),
    )
}

private fun JsonObject.toTimelineTree(): TimelineTree? {
    val id = text("id") ?: return null
    val tasks = this["tasks"].asObjectList().mapNotNull { it.toTimelineTask() }
    return TimelineTree(
        id = id,
        title = text("title") ?: text("name") ?: "",
        description = detail("description"),
        createdAt = timeLabel(this["createdAt"]),
        tasks = buildTaskHierarchy(tasks),
    )
}

private fun JsonObject.toTimelineTask(): TimelineTask? {
    val id = text("id") ?: return null
    val (completed, total) = doneCounts()
    return TimelineTask(
        id = id,
        parentId = text("parent") ?: text("parentId"),
        title = text("title") ?: text("name") ?: "未命名任务",
        note = detail("note"),
        details = detail("details"),
        status = text("status") ?: "",
        priority = text("priority"),
        completed = completed.coerceAtLeast(0),
        total = total.coerceAtLeast(0),
        weight = (this["weight"].doubleOrNull() ?: 1.0).takeIf { it > 0.0 } ?: 1.0,
        history = this["history"].asTextLines(),
    )
}

private fun JsonObject.toTimelineReport(): TimelineReport? {
    val id = text("id") ?: return null
    val summary = this["summary"] as? JsonObject
    return TimelineReport(
        id = id,
        level = text("level") ?: "",
        start = timeLabel(this["start"]),
        end = timeLabel(this["end"]),
        progress = (summary?.get("progress") ?: this["progress"]).asTextLines(),
        uncertainties = (summary?.get("uncertainties") ?: this["uncertainties"]).asTextLines(),
        userActions = (summary?.get("userActions") ?: this["userActions"]).asTextLines(),
    )
}

private fun buildTaskHierarchy(tasks: List<TimelineTask>): List<TimelineTask> {
    if (tasks.isEmpty()) return emptyList()
    val byId = HashMap<String, TimelineTask>()
    tasks.forEach { byId[it.id] = it }
    val childrenByParent = HashMap<String, MutableList<TimelineTask>>()
    val roots = ArrayList<TimelineTask>()
    tasks.forEach { task ->
        val parent = task.parentId
        if (parent != null && parent != task.id && byId.containsKey(parent)) {
            childrenByParent.getOrPut(parent) { ArrayList() }.add(task)
        } else {
            roots.add(task)
        }
    }
    fun attach(task: TimelineTask, ancestors: Set<String>): TimelineTask {
        if (task.id in ancestors) return task.copy(children = emptyList())
        val nextAncestors = ancestors + task.id
        val kids = childrenByParent[task.id].orEmpty().map { child ->
            if (child.id == task.id) child.copy(children = emptyList()) else attach(child, nextAncestors)
        }
        return task.copy(children = kids)
    }
    val rootList = if (roots.isEmpty()) tasks else roots
    return rootList.map { attach(it, emptySet()) }
}

private fun JsonObject.doneCounts(): Pair<Int, Int> {
    val element = this["done"] ?: return 0 to 0
    return when (element) {
        is JsonArray -> (element.getOrNull(0).intOrNull() ?: 0) to (element.getOrNull(1).intOrNull() ?: 0)
        is JsonObject -> (element["completed"].intOrNull() ?: 0) to (element["total"].intOrNull() ?: 0)
        is JsonPrimitive -> element.contentOrNull?.toIntOrNull()?.let { it to it } ?: (0 to 0)
        else -> 0 to 0
    }
}

private fun JsonObject.text(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

private fun JsonObject.detail(key: String): String? {
    val element = this[key] ?: return null
    if (element is JsonNull) return null
    if (element is JsonPrimitive) return element.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    return element.toString().trim().takeIf { it.isNotEmpty() && it != "null" }
}

private fun JsonElement?.asObjectList(): List<JsonObject> = when (this) {
    null, JsonNull -> emptyList()
    is JsonArray -> mapNotNull { it as? JsonObject }
    is JsonObject -> listOf(this)
    else -> emptyList()
}

private fun JsonElement?.asTextLines(): List<String> = when (this) {
    null, JsonNull -> emptyList()
    is JsonArray -> mapNotNull { it.asTextLine() }
    else -> listOfNotNull(asTextLine())
}

private fun JsonElement?.asTextLine(): String? = when (this) {
    null, JsonNull -> null
    is JsonPrimitive -> contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    is JsonArray -> mapNotNull { it.asTextLine() }.joinToString(" ").takeIf { it.isNotEmpty() }
    is JsonObject -> text("text") ?: text("title") ?: text("summary") ?: text("message") ?: text("note")
    else -> null
}

private fun JsonElement?.asErrorText(): String? = when (this) {
    null, JsonNull -> null
    is JsonPrimitive -> contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    is JsonArray -> mapNotNull { it.asTextLine() }.joinToString("；").takeIf { it.isNotEmpty() }
    is JsonObject -> text("message") ?: text("error") ?: text("code")
    else -> null
}

private fun JsonElement?.intOrNull(): Int? =
    (this as? JsonPrimitive)?.contentOrNull?.trim()?.toIntOrNull()

private fun JsonElement?.doubleOrNull(): Double? =
    (this as? JsonPrimitive)?.contentOrNull?.trim()?.toDoubleOrNull()

private fun timeLabel(element: JsonElement?): String? {
    val primitive = element as? JsonPrimitive ?: return null
    if (primitive is JsonNull) return null
    val raw = primitive.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (!primitive.isString) {
        return raw.toDoubleOrNull()?.let { formatEpoch(it.toLong()) }
    }
    parseInstantOrNull(raw)?.let { return formatInstant(it) }
    return raw.toDoubleOrNull()?.let { formatEpoch(it.toLong()) } ?: raw
}

private fun parseInstantOrNull(raw: String): Instant? =
    runCatching { Instant.parse(raw) }.getOrNull()
        ?: runCatching { OffsetDateTime.parse(raw).toInstant() }.getOrNull()

private fun formatInstant(instant: Instant): String =
    instant.atZone(ZoneId.systemDefault()).format(TimelineStampFormatter)

private fun formatEpoch(value: Long): String {
    val millis = when {
        value >= 100_000_000_000L -> value
        value >= 1_000_000_000L -> value * 1_000L
        else -> return value.toString()
    }
    return formatInstant(Instant.ofEpochMilli(millis))
}

