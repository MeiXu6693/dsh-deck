package com.meixu6693.dshdeck.harness

import com.meixu6693.dshdeck.cap.sandbox.sessionPreferences
import android.content.Context
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.cap.sandbox.SandboxDirs
import com.meixu6693.dshdeck.cap.sandbox.WorkspaceKey
import java.util.UUID

/** Android conversation and workspace lookup for sessions created directly by the DSH scheduler. */
internal class HarnessConversationLinks(context: Context) {
    private val links = context.sessionPreferences("harness-scheduled-conversations")

    fun workspace(conversation: String): WorkspaceKey? = read(conversation)?.second

    fun session(conversation: String, workspace: WorkspaceKey): String? =
        read(conversation)?.takeIf { it.second == workspace }?.first

    fun conversation(session: String): String? = conversationKey(session).takeIf { read(it)?.first == session }

    fun link(session: String, workspace: WorkspaceKey): String? {
        val id = conversationKey(session)
        val previous = read(id)
        if (previous != null) return id.takeIf { previous == (session to workspace) }
        return id.takeIf { links.edit().putString(id, "$session\n${workspace.wire}").commit() }
    }

    private fun read(conversation: String): Pair<String, WorkspaceKey>? {
        val fields = links.getString(conversation, null)?.split('\n', limit = 2) ?: return null
        if (fields.size != 2) return null
        return fields[0] to WorkspaceKey.parse(fields[1])
    }

    private fun conversationKey(session: String) =
        UUID.nameUUIDFromBytes("harness-scheduled\u0000$session".encodeToByteArray()).toString()
}

internal suspend fun resolveScheduledConversation(
    context: Context,
    task: HarnessSchedule,
    control: HarnessHostControl,
): String? {
    val receipt = task.receipt ?: return findHarnessConversation(context, task.target)
    findHarnessConversation(context, receipt.session)?.let { return it }
    val cwd = control.sessionDirectory(receipt.session) ?: return null
    val app = context.applicationContext as DeckApp
    val dirs = SandboxDirs(app)
    val workspace = task.involvedSessions.asSequence().filter { it != receipt.session }
        .mapNotNull { findHarnessConversation(app, it) }
        .map(app.workspaceResolver::resolve)
        .firstOrNull { cwd == "/workspace/${dirs.workspace(it).name}" || cwd == dirs.workspace(it).canonicalPath }
        ?: return null
    return synchronized(app.conversations) {
        val id = HarnessConversationLinks(app).link(receipt.session, workspace) ?: return@synchronized null
        if (workspace is WorkspaceKey.Project && app.conversations.projectId(id) != workspace.id) {
            app.conversations.setProject(id, workspace.id)
        }
        app.conversations.setTitle(id, task.title)
        id
    }
}
