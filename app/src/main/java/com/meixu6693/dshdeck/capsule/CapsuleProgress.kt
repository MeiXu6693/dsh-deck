package com.meixu6693.dshdeck.capsule

import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.chat.ui.StepRow
import com.meixu6693.dshdeck.core.agent.TaskState
import com.meixu6693.dshdeck.core.run.record.RunEvent
import com.meixu6693.dshdeck.core.tool.PACKAGE_NAME_RE
import com.meixu6693.dshdeck.i18n.tr
import com.meixu6693.dshdeck.i18n.uiLocale

data class CapsuleProgress(
    val steps: List<String> = emptyList(),
    val places: List<String> = emptyList(),
)

/** 每个任务独立维护。流式正文变化时复用步骤和位置，避免反复整理整个活动列表。 */
internal class CapsuleSteps(
    private val appLabel: (String) -> String,
    private val toolLabel: (String) -> String,
) {
    private val reasons = mutableMapOf<Int, String>()
    private var previous: List<RunEvent.Activity>? = null
    private var locale = uiLocale()
    private var progress = CapsuleProgress()

    fun update(state: TaskState, activities: List<RunEvent.Activity>): CapsuleProgress {
        if (state is TaskState.Running && state.step > 0) {
            val note = (state.narration ?: state.reason)?.takeIf(String::isNotBlank)
            if (note != null && reasons.put(state.step, note) != note) previous = null
        }
        val currentLocale = uiLocale()
        if (previous === activities && locale == currentLocale) return progress
        progress = CapsuleProgress(rows(activities), CapsuleThreads.places(activities, appLabel))
        locale = currentLocale
        previous = activities
        return progress
    }

    private fun rows(activities: List<RunEvent.Activity>): List<String> {
        val steps = ArrayDeque<String>()
        val shown = mutableSetOf<Int>()
        var lastTitle: String? = null
        var lastFailed = false
        for (a in activities) {
            val target = a.target?.takeIf(String::isNotBlank)?.let {
                when {
                    it.startsWith("网站 ") -> it.removePrefix("网站 ")
                    PACKAGE_NAME_RE.matches(it) -> appLabel(it)
                    else -> it
                }
            }
            val row = if (a.kind == "observe") {
                if (target == null && !a.failed) continue
                val title = if (target == null) toolLabel(a.label)
                    else a.title?.takeIf(String::isNotBlank)?.let { tr(R.string.step_viewed_part, target, it) }
                        ?: tr(R.string.step_viewed, target)
                if (title == lastTitle && a.failed == lastFailed) continue
                StepRow(title)
            } else {
                // DSH 与手机操作分别计步，序号相同也不能共用用意。
                val reason = if (a.source != "harness" && shown.add(a.step)) reasons[a.step].orEmpty() else ""
                StepRow(listOfNotNull(toolLabel(a.label), target).joinToString(" · "), reason)
            }
            lastTitle = row.title
            lastFailed = a.failed
            if (steps.size == CapsuleCards.STEPS) steps.removeFirst()
            steps.addLast(row.text)
        }
        return steps.toList()
    }
}
