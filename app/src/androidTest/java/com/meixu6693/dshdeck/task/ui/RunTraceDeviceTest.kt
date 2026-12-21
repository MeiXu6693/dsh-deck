package com.meixu6693.dshdeck.task.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.meixu6693.dshdeck.ChineseUi
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.core.model.ChatModel
import com.meixu6693.dshdeck.core.model.Message
import com.meixu6693.dshdeck.core.model.ToolSpec
import com.meixu6693.dshdeck.core.model.BearerToken
import com.meixu6693.dshdeck.core.model.Capabilities
import com.meixu6693.dshdeck.core.model.ResponsesModel
import com.meixu6693.dshdeck.settings.Prerequisites
import com.meixu6693.dshdeck.task.TaskEnvironment
import com.meixu6693.dshdeck.task.testTasks
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import com.meixu6693.dshdeck.settings.ui.models.edit
import com.meixu6693.dshdeck.settings.ui.models.use
import androidx.activity.ComponentActivity

/** Exercise trace settings, a local Responses request and the real trace component. */
@RunWith(AndroidJUnit4::class)
class RunTraceDeviceTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun releaseIgnoresAPreviouslyEnabledRecordingPreference() {
        org.junit.Assume.assumeFalse(com.meixu6693.dshdeck.record.DetailedTraces.supportedBuild)
        val app = compose.activity.application as DeckApp
        val prefs = app.getSharedPreferences("trace_settings", android.content.Context.MODE_PRIVATE)
        val previous = prefs.getBoolean("enabled", false)
        try {
            prefs.edit().putBoolean("enabled", true).apply()
            assertTrue(!app.detailedTraces.enabled && app.detailedTraces.ticket() == null)
            assertTrue(app.detailedTraces.start(null, "release-check") == null)
        } finally {
            prefs.edit().putBoolean("enabled", previous).apply()
        }
    }

    @Test fun recordsAndViewsALocalRequest() {
        org.junit.Assume.assumeTrue(com.meixu6693.dshdeck.record.DetailedTraces.supportedBuild)
        val app = compose.activity.application as DeckApp
        val previous = app.detailedTraces.enabled
        val previousLimit = app.detailedTraces.limitMiB
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    return MockResponse().setHeader("Content-Type", "application/json")
                    .setBody("""{"status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":"完成"}]}],"usage":{"input_tokens":1200,"input_tokens_details":{"cached_tokens":512},"output_tokens":2}}""")
                }
            }
            server.start()
            val model = ResponsesModel(server.url("/v1").toString(), BearerToken.fixed(null), "trace-device",
                Capabilities(true, false, 128_000, false), OkHttpClient())
            try {
                app.detailedTraces.setEnabled(false)
                // One local request exercises clipping without a long task or a large chat reply.
                val fixture = object : ChatModel by model {
                    override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>) =
                        model.complete(system + " fixture".repeat(5_000), messages, tools)
                }
                testTasks.modelFactory = { _, _ -> fixture }
                testTasks.lightModelFactory = { _, _ -> null }
                testTasks.visionModelFactory = { _, _ -> null }
                app.detailedTraces.setLimitMiB(37)
                app.detailedTraces.setEnabled(true)
                assertTrue(com.meixu6693.dshdeck.record.DetailedTraces(app).limitMiB == 37)
                val store = com.meixu6693.dshdeck.record.RunStore(app)
                val previousIds = store.list().mapTo(hashSetOf()) { it.id }
                compose.runOnUiThread {
                    app.chat.newConversation()
                    assertTrue(app.chat.send("请回复完成，TRACE_FIXTURE", Prerequisites.Check(emptyList())))
                }
                val run = checkNotNull(com.meixu6693.dshdeck.cap.phone.a11y.DeviceSupport.pollUntil(30_000) {
                    store.list().firstOrNull { it.id !in previousIds && "TRACE_FIXTURE" in it.goal }
                })
                compose.setContent {
                    com.meixu6693.dshdeck.ui.theme.DeckTheme { RunTraceSection(run.id) }
                }
                compose.waitUntil(10_000) { compose.onAllNodesWithText("详细 Trace").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText("详细 Trace").performClick()
                // 页面在任务刚开始时就打开了:请求那一行要等这次请求录完、页面重读之后才出来
                val usage = "输入 1200 · 缓存读取 512 · 未命中 688"
                compose.waitUntil(30_000) { compose.onAllNodesWithText(usage, substring = true).fetchSemanticsNodes().isNotEmpty() }
                compose.waitUntil(30_000) { !app.detailedTraces.store.recording(run.id) }
                // 请求正文被截过,录完的整次 Trace 仍标「部分记录」
                compose.waitUntil(5_000) { compose.onAllNodesWithText("部分记录").fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText(usage, substring = true).performSemanticsAction(SemanticsActions.OnClick)
                compose.onNodeWithText("保存本次 Trace").assertExists()
                val bytes = ByteArrayOutputStream().also { app.detailedTraces.store.archive(run.id)!!.save(it, false) }.toByteArray()
                assertTrue(bytes.isNotEmpty() && "TRACE_FIXTURE" !in bytes.decodeToString())
            } finally {
                app.detailedTraces.setEnabled(previous)
                app.detailedTraces.setLimitMiB(previousLimit)
                testTasks.modelFactory = TaskEnvironment.defaultModelFactory
                testTasks.lightModelFactory = TaskEnvironment.defaultLightModelFactory
                testTasks.visionModelFactory = TaskEnvironment.defaultVisionModelFactory
            }
        }
    }
}
