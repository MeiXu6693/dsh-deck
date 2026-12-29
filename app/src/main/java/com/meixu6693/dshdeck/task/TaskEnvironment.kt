package com.meixu6693.dshdeck.task

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow

/** 由应用进程持有的任务显示状态和评测钩子。 */
class TaskEnvironment {
    /** 显示中的任务的虚拟屏编号;没有任务、或还没建过屏(用到系统命令、事件工具或第一次打开 App 时才建)时为 -1。 */
    val agentDisplayId = MutableStateFlow(-1)

    val evalHooks = EvalHooks()

    /** 给出进程里那一份的 Application。 */
    interface Owner {
        val tasks: TaskEnvironment
    }

    companion object {
        fun of(context: Context): TaskEnvironment = (context.applicationContext as Owner).tasks
    }
}
