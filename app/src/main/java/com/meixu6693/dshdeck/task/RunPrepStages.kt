package com.meixu6693.dshdeck.task

import android.util.Log
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.core.run.record.RunSink
import com.meixu6693.dshdeck.record.RunStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.meixu6693.dshdeck.task.TaskRun.Companion.TAG

/** Only identifies the DSH turn in local records. The SDK owns model selection and inference. */
internal object HarnessModelLabel : com.meixu6693.dshdeck.core.model.ChatModel {
    override val name = "DeepSeek Harness"
    override val capabilities = com.meixu6693.dshdeck.core.model.Capabilities(true, false, 0, false)
    override suspend fun complete(
        system: String,
        messages: List<com.meixu6693.dshdeck.core.model.Message>,
        tools: List<com.meixu6693.dshdeck.core.model.ToolSpec>,
    ): com.meixu6693.dshdeck.core.model.ModelReply = error("The Harness owns model calls")
}

internal suspend fun TaskRun.assembleRecord(a: RunAssembly): RunRecord {
    var record by a::record
    var runStore by a::runStore
    val resources = a.resources
    val traces = a.traces
    val traceTicket = a.traceTicket
    // 记录开不起来就不记,任务照跑
    val sink: RunSink = withContext(Dispatchers.IO) {
        runCatching {
            val runs = RunStore(service).also { runStore = it }
            runs.open(goal).also { opened ->
                record = opened
                runState._runId.value = opened.runId
                service.rememberRecord(this@assembleRecord, opened.runId)
                mcpExternalId?.let { ext ->
                    (service.application as? com.meixu6693.dshdeck.DeckApp)?.remoteTasks?.rememberRun(ext, opened.runId)
                }
            }
        }.onFailure { Log.w(TAG, "run record unavailable, running without it", it) }.getOrNull()
    } ?: RunSink.NONE
    val trace = record?.takeIf { traceTicket != null }?.let { run ->
        resources.acquire(Dispatchers.IO, traces.store::finish) { traces.start(traceTicket, run.runId) }
    }
    return RunRecord(sink, trace)
}
