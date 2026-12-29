package com.meixu6693.dshdeck.harness

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.meixu6693.dshdeck.cap.sandbox.SandboxDirs
import com.meixu6693.dshdeck.cap.sandbox.WorkspaceKey
import com.meixu6693.dshdeck.core.agent.ExternalTurn
import com.meixu6693.dshdeck.core.agent.TaskState
import com.meixu6693.dshdeck.core.model.ToolSpec
import com.meixu6693.dshdeck.core.safety.gate.ConfirmationRequest
import com.meixu6693.dshdeck.core.tool.ToolExecution
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * One real OpenCode Go `deepseek-v4.1-flash` turn through the production SDK
 * host. It asserts only the model's answer; credentials never leave the app
 * process and are never logged.
 */
@RunWith(AndroidJUnit4::class)
class HarnessLiveModelDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun openCodeGoFlashAnswers() = runBlocking {
        val answer = runLive("Reply with exactly FLASH_OK and nothing else. Do not call any tool.")
        assertTrue("unexpected live answer: $answer", answer.contains("FLASH_OK"))
    }

    @Test
    fun modelReadsSettingsThroughTheMcpCatalog() = runBlocking {
        val answer = runLive(
            "Use the deck_settings tools: call search_settings with query \"channel\", then get_setting for " +
                "updates.channel. Reply with exactly SETTINGS=<value> and nothing else. Do not change any setting.",
        )
        assertTrue("unexpected settings answer: $answer", answer.contains("latest") || answer.contains("alpha"))
    }

    private suspend fun runLive(prompt: String): String {
        assumeTrue(context.packageName.endsWith(".harness"))
        val access = HarnessAccess.open(context)
        val dirs = SandboxDirs(context)
        val key = WorkspaceKey.Conversation("live-model-${UUID.randomUUID()}")
        val project = dirs.workspace(key)
        project.mkdirs()
        val turn = object : ExternalTurn {
            override val prompt = prompt
            override val tools = emptyList<ToolSpec>()

            override fun preview(text: String) = Unit

            override suspend fun call(name: String, arguments: JsonObject): ToolExecution =
                ToolExecution(buildJsonObject { put("ok", false) })

            override suspend fun approve(request: ConfirmationRequest): Boolean = false
        }
        val state = try {
            withTimeout(240_000) {
                val host = HarnessSdkSessionHost.get(context)
                host.withControl(access.sandbox, access.configuration) { control ->
                    val selected = control.modelSelection()
                    assumeTrue(
                        "Select OpenCode Go deepseek-v4.1-flash in DSH for this live check",
                        selected.provider == "opencode-go" && selected.model == "deepseek-v4.1-flash",
                    )
                    host.run(
                        access.sandbox,
                        access.configuration,
                        key.wire,
                        "/workspace/${project.name}",
                        harnessSessionId("live-model-probe", key),
                        turn,
                    )
                }
            }
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                runCatching { dirs.deleteWorkspace(key) }
            }
        }
        assertTrue("live model turn did not succeed: $state", state is TaskState.Succeeded)
        return (state as TaskState.Succeeded).answer.trim()
    }
}
