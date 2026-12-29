package com.meixu6693.dshdeck.task

import com.meixu6693.dshdeck.core.agent.GateReason
import com.meixu6693.dshdeck.core.agent.RunProgress
import com.meixu6693.dshdeck.core.agent.TaskState
import com.meixu6693.dshdeck.core.safety.gate.ConfirmationRequest
import com.meixu6693.dshdeck.core.safety.gate.IrrevAction
import com.meixu6693.dshdeck.core.run.RunOrigin
import com.meixu6693.dshdeck.i18n.ChineseTexts
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class TaskChipLabelTest {
    @get:Rule val texts = ChineseTexts()
    private val running = TaskState.Running(3, "private note", reason = "private reason")
    private fun label(state: TaskState) = taskChip(RunOrigin.Ui, state)

    @Test fun onlyActiveUserStartedTasksRequestAChip() {
        for (origin in RunOrigin.entries - RunOrigin.Ui) assertNull(taskChip(origin, running))
        for (state in listOf(TaskState.Idle, TaskState.Held(GateReason.queued("next")), TaskState.Cancelled, TaskState.Succeeded("done"))) {
            assertNull(label(state))
        }
    }

    @Test fun compactLabelKeepsProgressAndToolDetailsPrivate() {
        for (tool in listOf(null, "phone_observe", "phone_tap", "phone_system_command")) {
            assertEquals("正在执行", label(running.copy(tool = tool, progress = RunProgress.Batch(20))))
        }
        assertEquals("正在执行", label(running.copy(progress = RunProgress.Task("private", 5, 8, null))))
        assertEquals("正在准备", taskChip(RunOrigin.Ui, running.copy(step = 0)))
        assertEquals("正在执行", label(running.copy(step = 1, tool = "phone_tap")))
        assertEquals("正在执行", taskChip(RunOrigin.Ui, running))
        assertEquals("正在思考", chipDetail(running))
    }

    @Test fun personalDetailsNeverBecomeWaitingLabels() {
        val request = ConfirmationRequest(IrrevAction.order, "private recipient", "private content", null, "app")
        assertEquals("等你同意", label(TaskState.WaitingConfirmation(request)))
        assertEquals("等你回答", label(TaskState.WaitingInput("private question")))
        assertEquals("等你接手", label(TaskState.WaitingTakeover("payment", "private", amount = "999")))
        assertEquals("等待解锁", label(TaskState.Held(TaskGate.LOCKED)))
    }
}
