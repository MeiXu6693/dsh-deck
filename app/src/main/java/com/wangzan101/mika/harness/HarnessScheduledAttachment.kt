package com.wangzan101.mika.harness

import android.content.Context
import com.wangzan101.mika.core.agent.ExternalAgent
import com.wangzan101.mika.core.agent.ExternalTurn
import com.wangzan101.mika.core.agent.TaskState

/** An Android operation context for a turn already enqueued and owned by DSH. */
internal data class HarnessScheduledAttachment(
    val conversation: String,
    val session: String,
    val message: String,
    val title: String,
)

internal class HarnessScheduledAgent(
    private val context: Context,
    private val attachment: HarnessScheduledAttachment,
) : ExternalAgent {
    override suspend fun run(turn: ExternalTurn): TaskState =
        HarnessSdkSessionHost.get(context).attachScheduled(attachment, turn)
}
