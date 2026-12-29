package com.meixu6693.dshdeck.task

import android.util.Log
import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.chat.ConversationStore
import com.meixu6693.dshdeck.task.ConfirmationNotifier
import com.meixu6693.dshdeck.core.agent.AgentLoop
import com.meixu6693.dshdeck.core.agent.JudgedOutcome
import com.meixu6693.dshdeck.core.agent.LearnGate
import com.meixu6693.dshdeck.core.agent.OutcomeJudge
import com.meixu6693.dshdeck.core.agent.RunOutcome
import com.meixu6693.dshdeck.core.agent.StopSummary
import com.meixu6693.dshdeck.core.agent.TaskState
import com.meixu6693.dshdeck.core.agent.Turn
import com.meixu6693.dshdeck.core.assembly.knownTools
import com.meixu6693.dshdeck.core.model.ChatModel
import com.meixu6693.dshdeck.core.run.record.RunEvent
import com.meixu6693.dshdeck.core.learn.replay.RouteRecorder
import com.meixu6693.dshdeck.core.tool.ToolDispatcher
import com.meixu6693.dshdeck.core.tool.ToolIndex
import com.meixu6693.dshdeck.knowledge.FileRouteStore
import com.meixu6693.dshdeck.record.RunStore
import com.meixu6693.dshdeck.ui.ToolLabels
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class RunResultContext(
    val dispatcher: ToolDispatcher,
    val agent: AgentLoop,
    val model: ChatModel, val light: ChatModel?, val runStore: RunStore?,
    val routesOn: Boolean, val priorTurns: List<Turn>,
)

internal class RunTeardown(
    private val service: TaskService,
    private val conversationId: String,
    private val goal: String,
    private val state: TaskRunState,
    private val resultContext: () -> RunResultContext?,
    private val routeStore: FileRouteStore,
    private val workflowAttemptId: () -> String?,
) {
    /** 真正失败后的断点交代:只按记录拼,不再请模型,也不把短失败原因改写成成功。 */
    suspend fun checkpointSummary(): String? {
        val k = resultContext()
        val runId = state._runId.value
        val recorded = withContext(Dispatchers.IO) {
            try {
                runId?.let { id -> k?.runStore?.events(id) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
        val events = recorded?.takeIf { StopSummary.worthSaying(it, null) } ?: synchronized(state.activityLog) { state.activityLog.toList() }
        if (!StopSummary.worthSaying(events, null)) return null
        val lang = com.meixu6693.dshdeck.i18n.AppLanguage.resolved(service).tag
        val labels = ToolLabels(knownTools())
        return StopSummary.plain(k?.agent?.taskText ?: goal, events, null, labels::label, {
            ConfirmationNotifier.appLabel(service, it)
        }, language = lang)
    }

    /** DSH 只根据运行记录生成停止摘要。仅已创建本地客户端的任务可使用自己的模型。 */
    suspend fun stopSummary(draft: String?): String? {
        val k = resultContext()
        val runId = state._runId.value
        val recorded = withContext(Dispatchers.IO) { runId?.let { id -> runCatching { k?.runStore?.events(id) }.getOrNull() } }
        val events = recorded?.takeIf { e -> e.any { it is RunEvent.Activity } } ?: synchronized(state.activityLog) { state.activityLog.toList() }
        if (!StopSummary.worthSaying(events, draft)) return null
        val lang = com.meixu6693.dshdeck.i18n.AppLanguage.resolved(service).tag
        val labels = ToolLabels(knownTools())
        val appLabel: (String) -> String = { ConfirmationNotifier.appLabel(service, it) }
        if (k == null) return StopSummary.plain(goal, events, draft, labels::label, appLabel, lang)
        return StopSummary(k.light ?: k.model, k.model, language = lang)
            .summarize(k.agent.taskText ?: goal, events, draft, labels::label, appLabel)
    }

    /**
     * 结果交给用户之后调用(不拖慢、不改交出的回答):回答按用户的要求判结局([OutcomeJudge],轻量模型优先),
     * 记进运行记录和这一轮对话;只有办成的([LearnGate])才记路线、给回放的路线记成功。
     * 放弃、失败、取消的不判(结局已经清楚),返回 null;判不成是 [RunOutcome.Unknown]。
     */
    suspend fun settleOutcome(end: TaskState, conversations: ConversationStore): JudgedOutcome? {
        val k = resultContext() ?: return null
        if (end !is TaskState.Succeeded) return null
        val judged = OutcomeJudge(k.light ?: k.model, k.model).judge(k.agent.taskText ?: goal, end.answer, k.priorTurns)
        val runId = state._runId.value
        if (runId != null) withContext(Dispatchers.IO) {
            k.runStore?.append(runId, judged.event(System.currentTimeMillis()))
            if (BuildConfig.DEBUG) k.runStore?.mirrorToExternal(runId)
            runCatching { conversations.updateTurn(conversationId, runId) { it.copy(result = judged.outcome.wire) } }
                .onFailure { Log.w(TAG, "could not save run outcome", it) }
        }
        k.agent.noteOutcome(judged.outcome)
        // 只有办成的才记成路线;从落盘的运行事件里取
        if (workflowAttemptId() == null && runId != null && LearnGate.shouldSaveRoute(k.routesOn, end, judged.outcome, runId, goal)) k.runStore?.let { s ->
            saveRoute(goal, withContext(Dispatchers.IO) { s.events(runId) }, k.dispatcher.index)
        }
        return judged
    }

    /** 办成的运行记成路线;记不成(不该记、写盘失败)不影响任务结局。 */
    private suspend fun saveRoute(goal: String, events: List<RunEvent>, tools: ToolIndex) = withContext(Dispatchers.IO) {
        runCatching {
            val route = RouteRecorder.record(goal, events, System.currentTimeMillis(), tools) ?: return@runCatching
            val versions = route.packages.mapNotNull { p ->
                runCatching { service.packageManager.getPackageInfo(p, 0).versionName }.getOrNull()?.let { p to it }
            }.toMap()
            routeStore.putReplacing(route.copy(appVersions = versions))
        }.onFailure { Log.w(TAG, "route not saved", it) }
    }

    private companion object {
        const val TAG = "DeckTask"
    }
}
