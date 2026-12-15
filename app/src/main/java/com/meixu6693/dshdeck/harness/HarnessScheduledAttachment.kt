package com.meixu6693.dshdeck.harness

import android.content.Context
import com.meixu6693.dshdeck.core.agent.ExternalAgent
import com.meixu6693.dshdeck.core.agent.ExternalTurn
import com.meixu6693.dshdeck.core.agent.TaskState

/** An Android operation context for a turn already enqueued and owned by DSH. */
internal data class HarnessScheduledAttachment(
    val conversation: String,
    val session: String,
    val message: String,
    val title: String,
    val permissionIdentity: String? = null,
)

internal class HarnessScheduledAgent(
    private val context: Context,
    private val attachment: HarnessScheduledAttachment,
) : ExternalAgent {
    override suspend fun run(turn: ExternalTurn): TaskState =
        HarnessSdkSessionHost.get(context).attachScheduled(attachment, turn)
}
