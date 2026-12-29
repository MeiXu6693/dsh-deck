package com.meixu6693.dshdeck.core.testing

import com.meixu6693.dshdeck.core.action.OutwardPacing
import com.meixu6693.dshdeck.core.agent.ExternalAgent
import com.meixu6693.dshdeck.core.agent.HarnessRun
import com.meixu6693.dshdeck.core.agent.TaskState
import com.meixu6693.dshdeck.core.assembly.harnessPhoneDispatcher
import com.meixu6693.dshdeck.core.run.LocalInteraction
import com.meixu6693.dshdeck.core.run.RunId
import com.meixu6693.dshdeck.core.run.RunInbox
import com.meixu6693.dshdeck.core.run.RunProvenance
import com.meixu6693.dshdeck.core.run.RunSpec
import com.meixu6693.dshdeck.core.run.record.RunSink
import com.meixu6693.dshdeck.core.screen.uistate.ScreenPort
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

internal class PhoneCall(val name: String, args: String = "{}") {
    val arguments = Json.parseToJsonElement(args).jsonObject
}

/** One script per task. Results are numbered from 1, matching the order in the script. */
internal class PhoneScenario(
    screen: ScreenPort,
    vararg calls: PhoneCall,
    goal: String = "Test",
    provenance: RunProvenance = RunProvenance(),
    sink: RunSink = RunSink.NONE,
    selfPackage: String = "test.app",
    maxSteps: Int = 60,
    timeout: Long = 5000,
    inlineScreen: Boolean = false,
    end: TaskState = TaskState.Succeeded("done"),
) {
    private val spec = RunSpec(RunId("phone"), goal, "test", provenance = provenance)
    val inbox = RunInbox()
    private val results = mutableListOf<JsonObject>()
    var offered = emptyList<String>()
        private set
    val task = HarnessRun(
        ExternalAgent { turn ->
            offered = turn.tools.map { it.name }
            for (call in calls) results += turn.call(call.name, call.arguments).content
            end
        },
        harnessPhoneDispatcher(spec, screen, inlineScreen = inlineScreen), gate = {}, interaction = LocalInteraction,
        selfPackage = selfPackage, outwardPacing = OutwardPacing.Off, maxSteps = maxSteps,
        inputTimeoutMs = timeout, confirmTimeoutMs = timeout, userScreens = null, sink = sink, trace = null,
    )

    suspend fun run() = task.run(spec, inbox)
    fun result(number: Int): JsonObject = results[number - 1]
}
