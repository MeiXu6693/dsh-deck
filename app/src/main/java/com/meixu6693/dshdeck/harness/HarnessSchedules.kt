package com.meixu6693.dshdeck.harness

import android.content.Context
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.R
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

internal data class HarnessSchedule(
    val id: String,
    val title: String,
    val prompt: String,
    val status: String,
    val whenNext: Instant?,
    val revision: String?,
    val target: String?,
    val receipt: Receipt?,
    val executionActive: Boolean,
    val involvedSessions: List<String>,
) {
    data class Receipt(val session: String, val message: String, val delivered: Instant)

    fun phonePermissionIdentity(): String? {
        val destination = target?.takeIf { it.isNotBlank() } ?: return null
        val raw = listOf(id, destination, prompt).joinToString("\u0000")
        return java.security.MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    val active: Boolean get() = status == "active"

    companion object {
        fun from(row: JsonObject): HarnessSchedule {
            val delivery = row["lastDelivery"] as? JsonObject
            return HarnessSchedule(
                checkNotNull(row.field("id")),
                checkNotNull(row.field("title")),
                row.field("prompt").orEmpty(),
                checkNotNull(row.field("status")),
                if (row.field("status") == "active") {
                    val times = listOfNotNull(row.instant("scheduledAt"), row.instant("deliveryFloorEndsAt"))
                    times.maxOrNull()
                } else null,
                row.field("updatedAt"),
                (row["target"] as? JsonObject)?.field("sessionId"),
                delivery?.let {
                    Receipt(checkNotNull(it.field("targetSessionId")), checkNotNull(it.field("messageId")),
                        checkNotNull(it.instant("deliveredAt")))
                },
                (row["executionActive"] as? JsonPrimitive)?.booleanOrNull == true,
                (row["involvedSessionIds"] as? JsonArray).orEmpty().mapNotNull {
                    (it as? JsonPrimitive)?.contentOrNull
                },
            )
        }
    }
}

internal class HarnessSchedules(private val context: Context) {
    suspend fun list(): List<HarnessSchedule> = control { loadSchedules(it) }

    suspend fun setActive(task: HarnessSchedule, active: Boolean) {
        control { checkResult(it.setScheduleActive(task.id, active, task.revision)) }
        HarnessAlarm.refresh(context)
    }

    suspend fun run(task: HarnessSchedule) {
        control { checkResult(it.runSchedule(task.id)) }
        HarnessAlarm.refresh(context)
    }

    suspend fun delete(task: HarnessSchedule) {
        control { checkResult(it.deleteSchedule(task.id, task.revision)) }
        HarnessAlarm.refresh(context)
    }

    suspend fun conversation(task: HarnessSchedule): String? = withContext(Dispatchers.IO) {
        findHarnessConversation(context, task.receipt?.session ?: task.target)
            ?: if (task.receipt == null) null else control { resolveScheduledConversation(context, task, it) }
    }

    suspend fun <T> control(block: suspend (HarnessHostControl) -> T): T = withContext(Dispatchers.IO) {
        val access = HarnessAccess.open(context)
        HarnessSdkSessionHost.get(context).withControl(access.sandbox, access.configuration, block)
    }

    private fun checkResult(result: JsonObject) {
        val error = when (result.field("code")) {
            null -> return
            "schedule_conflict" -> R.string.harness_schedule_conflict
            "schedule_execution_pending" -> R.string.harness_schedule_in_progress
            else -> R.string.harness_schedule_missing
        }
        error(context.getString(error))
    }
}

internal suspend fun loadSchedules(control: HarnessHostControl): List<HarnessSchedule> =
    control.schedules().map(HarnessSchedule::from)

internal fun findHarnessConversation(context: Context, sdkSession: String?): String? {
    if (sdkSession == null) return null
    val app = context.applicationContext as DeckApp
    HarnessConversationLinks(app).conversation(sdkSession)?.let { return it }
    return app.conversations.list(includeArchived = true).firstOrNull {
        harnessSessionId(it.id, com.meixu6693.dshdeck.chat.WorkspaceResolver.resolveFor(app, it.id)) == sdkSession
    }?.id
}

internal fun JsonObject.field(name: String): String? = (get(name) as? JsonPrimitive)?.contentOrNull
private fun JsonObject.instant(name: String): Instant? = field(name)?.let(Instant::parse)
