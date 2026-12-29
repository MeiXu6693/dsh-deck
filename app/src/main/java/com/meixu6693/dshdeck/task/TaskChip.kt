package com.meixu6693.dshdeck.task

import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.core.agent.TaskState
import com.meixu6693.dshdeck.core.assembly.harnessPhoneToolIndex
import com.meixu6693.dshdeck.core.run.RunOrigin
import com.meixu6693.dshdeck.i18n.tr
import com.meixu6693.dshdeck.ui.ToolLabels

private val tools by lazy { harnessPhoneToolIndex() }
private val labels by lazy { ToolLabels(tools) }

/** 收起时优先显示需要用户处理的事项，执行期间隐藏任务内容。 */
internal fun taskChip(origin: RunOrigin, state: TaskState): String? {
    if (origin != RunOrigin.Ui) return null
    val label = when (state) {
        is TaskState.WaitingConfirmation -> R.string.chat_wait_approval
        is TaskState.WaitingInput -> R.string.chat_wait_answer
        is TaskState.WaitingTakeover -> R.string.chip_take_over
        is TaskState.Held -> when {
            state.reason.queued -> return null
            state.reason == TaskGate.LOCKED -> R.string.task_wait_unlock
            state.reason.needsYou -> R.string.screens_needs_you
            else -> R.string.chat_paused
        }
        TaskState.Idle, is TaskState.Terminal -> return null
        is TaskState.Running -> return tr(
            if (state.step == 0) R.string.runtime_preparing else R.string.task_running)
    }
    return tr(label)
}

/** 没有旁白时展开卡片也能看懂当前动作；等模型时不沿用上一步的工具名。 */
internal fun chipDetail(state: TaskState.Running): String {
    val tool = state.tool
    return when {
        state.waitingForApp != null || state.step == 0 -> TaskService.describe(state).second
        tool == null -> tr(R.string.chip_thinking)
        else -> tr(R.string.task_step_note, state.step, state.narration?.takeIf { it.isNotBlank() }
            ?: state.reason?.takeIf { it.isNotBlank() } ?: tools[tool]?.let { labels.label(tool) } ?: tr(R.string.task_running))
    }
}
