package com.meixu6693.dshdeck.harness

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.task.TriggerRuntime
import com.meixu6693.dshdeck.ui.components.ActionSheet
import com.meixu6693.dshdeck.ui.components.EmptyNote
import com.meixu6693.dshdeck.ui.components.FooterNote
import com.meixu6693.dshdeck.ui.components.GroupCard
import com.meixu6693.dshdeck.ui.components.ListRow
import com.meixu6693.dshdeck.ui.components.DeckDialog
import com.meixu6693.dshdeck.ui.components.RowChevron
import com.meixu6693.dshdeck.ui.components.SheetAction
import com.meixu6693.dshdeck.ui.components.SubPage
import com.meixu6693.dshdeck.ui.theme.DeckIcons
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun HarnessPlansScreen(context: Context, onBack: () -> Unit, onOpenConversation: (String) -> Unit) {
    BackHandler(onBack = onBack)
    val client = remember(context) { HarnessSchedules(context.applicationContext) }
    val scope = rememberCoroutineScope()
    val refreshError = stringResource(R.string.harness_schedule_load_failed)
    var tasks by remember { mutableStateOf<List<HarnessSchedule>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<HarnessSchedule?>(null) }
    var deleting by remember { mutableStateOf<HarnessSchedule?>(null) }

    fun refresh(action: suspend () -> String? = { null }) {
        if (busy) return
        busy = true
        scope.launch {
            var message: String? = null
            try {
                message = action()
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                message = failure.message ?: refreshError
            } finally {
                try {
                    tasks = client.list()
                } catch (failure: CancellationException) {
                    throw failure
                } catch (failure: Exception) {
                    message = message ?: failure.message ?: refreshError
                } finally {
                    note = message
                    busy = false
                }
            }
        }
    }

    LaunchedEffect(client) { refresh() }
    SubPage(stringResource(R.string.harness_schedule_title), onBack, right = {
        TextButton(enabled = !busy, onClick = { refresh() }) { Text(stringResource(R.string.harness_schedule_refresh)) }
    }) {
        if (!HarnessAlarm.exact(context)) {
            TextButton(onClick = { context.startActivity(TriggerRuntime.exactAlarmSettings(context)) }) {
                Text(stringResource(R.string.harness_schedule_exact_needed))
            }
        }
        note?.let { FooterNote(it) }
        val current = tasks
        when {
            current == null && busy -> FooterNote(stringResource(R.string.harness_schedule_loading))
            current?.isEmpty() == true -> EmptyNote(stringResource(R.string.harness_schedule_empty))
            !current.isNullOrEmpty() -> GroupCard {
                val time = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withZone(ZoneId.systemDefault())
                current.forEachIndexed { index, task ->
                    val state = when (task.status) {
                        "active" -> stringResource(R.string.harness_schedule_active)
                        "paused" -> stringResource(R.string.harness_schedule_paused)
                        else -> stringResource(R.string.harness_schedule_ended)
                    }
                    val subtitle = task.whenNext?.let { stringResource(R.string.harness_schedule_next, time.format(it)) } ?: state
                    ListRow(DeckIcons.Clock, task.title, subtitle = subtitle, first = index == 0,
                        onClick = { if (!busy) selected = task }) { RowChevron() }
                }
            }
        }
    }
    selected?.let { task ->
        val delivered = stringResource(R.string.harness_schedule_delivered)
        val missingChat = stringResource(R.string.harness_schedule_chat_unavailable)
        ActionSheet(task.title, buildList {
            if (task.active || task.status == "paused") {
                add(SheetAction(context.getString(if (task.active) R.string.harness_schedule_pause else R.string.harness_schedule_resume)) {
                    refresh { client.setActive(task, !task.active); null }
                })
            }
            add(SheetAction(context.getString(R.string.plans_run_now)) {
                refresh {
                    client.run(task)
                    HarnessWakeService.start(context)
                    delivered
                }
            })
            add(SheetAction(context.getString(R.string.plans_open_chat)) {
                scope.launch {
                    try {
                        val id = client.conversation(task)
                        if (id == null) note = missingChat else onOpenConversation(id)
                    } catch (failure: CancellationException) {
                        throw failure
                    } catch (_: Exception) {
                        note = refreshError
                    }
                }
            })
            add(SheetAction(context.getString(R.string.confirm_delete), destructive = true) { deleting = task })
        }, onDismiss = { selected = null })
    }
    deleting?.let { task ->
        DeckDialog(
            title = { Text(stringResource(R.string.confirm_delete)) },
            text = { Text(task.title) },
            onDismissRequest = { deleting = null },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    refresh { client.delete(task); null }
                }) { Text(stringResource(R.string.confirm_delete)) }
            },
        )
    }
}
