package com.meixu6693.dshdeck.task

import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.core.agent.FailureCode
import com.meixu6693.dshdeck.core.agent.TaskState
import com.meixu6693.dshdeck.i18n.tr

/** Translate structured failures before publishing or saving the result. */
internal fun localizeTaskFailure(state: TaskState): TaskState {
    if (state !is TaskState.Failed) return state
    val reason = when (state.code) {
        FailureCode.ModelRateLimited -> tr(R.string.task_model_rate_limited)
        null -> return state
    }
    return state.copy(reason = reason)
}
