package com.meixu6693.dshdeck.ui.terminal

import android.content.Context
import com.meixu6693.dshdeck.cap.sandbox.WorkspaceKey
import com.meixu6693.dshdeck.task.TaskService

/**
 * 终端入口。App 内已没有原生终端页,调用只把用户带回 Deck(DSH Web)。
 */
object TerminalLauncher {
    fun open(context: Context, conversationId: String, title: String?) {
        context.startActivity(TaskService.openAppIntent(context, conversationId))
    }

    fun openWorkspace(context: Context, workspace: WorkspaceKey, title: String?) {
        context.startActivity(TaskService.openAppIntent(context))
    }
}
