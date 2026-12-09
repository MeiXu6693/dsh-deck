package com.meixu6693.dshdeck.task

import com.meixu6693.dshdeck.core.agent.TaskState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * 等待用户确认的任务状态。以前由原生确认页保存；确认页删除后只保留这份内存状态，
 * 供通知动作在任务已不在 state.runs 里时回退查询（见 TaskService.stateFor）。
 */
internal object PendingApprovals {
    private val pending = MutableStateFlow<Map<String, TaskState.WaitingConfirmation>>(emptyMap())

    internal fun update(run: String, state: TaskState?) {
        pending.update { requests ->
            if (state is TaskState.WaitingConfirmation) requests + (run to state) else requests - run
        }
    }

    internal fun waiting(run: String): TaskState? = pending.value[run]
}
