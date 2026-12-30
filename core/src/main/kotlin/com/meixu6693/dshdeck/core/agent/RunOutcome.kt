package com.meixu6693.dshdeck.core.agent

import com.meixu6693.dshdeck.core.run.record.RunEvent

/** 会话记录中的任务结果。 */
enum class RunOutcome(val wire: String) {
    Done("done"), Partial("partial"), NotPossible("not_possible"),
    /** 没有足够依据判定任务结果。 */
    Unknown("unknown");

    companion object {
        fun ofWire(s: String?): RunOutcome? = entries.firstOrNull { it.wire == s }

        /** 读取最后一条评测结果，缺失时返回 null。 */
        fun recorded(events: List<RunEvent>): RunOutcome? =
            events.filterIsInstance<RunEvent.OutcomeJudged>().lastOrNull()?.let { ofWire(it.outcome) ?: Unknown }
    }
}
