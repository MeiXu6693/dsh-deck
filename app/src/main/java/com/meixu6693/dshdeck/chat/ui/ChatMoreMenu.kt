package com.meixu6693.dshdeck.chat.ui

import com.meixu6693.dshdeck.core.frontdesk.DeskTaskView

/** 前台在这个对话里派过的一件事:[goal] 是交给后台的原话,[view] 是它此刻还在前台名单上时的样子。 */
internal data class DeskTaskItem(val taskId: String, val goal: String, val view: DeskTaskView?)

/**
 * 这个对话里前台派过的每件事,新派的在上。派单记在每一轮的 [Exchange.deskTasks] 里
 * (汇报那一轮的第一件是被汇报的那件,不算新派);还在前台名单上的补上它此刻的样子。
 */
internal fun deskTaskItems(exchanges: List<Exchange>, active: List<DeskTaskView>): List<DeskTaskItem> {
    val goals = LinkedHashMap<String, String>()
    exchanges.forEach { ex -> ex.deskCards.forEach { goals.putIfAbsent(it, ex.goal) } }
    active.forEach { goals.putIfAbsent(it.taskId, it.goal.orEmpty()) }
    val views = active.associateBy { it.taskId }
    return goals.map { (id, goal) ->
        val view = views[id]
        DeskTaskItem(id, view?.goal?.takeIf(String::isNotBlank) ?: goal, view)
    }.asReversed()
}
