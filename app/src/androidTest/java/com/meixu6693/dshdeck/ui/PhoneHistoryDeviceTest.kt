package com.meixu6693.dshdeck.ui

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.core.agent.Turn
import com.meixu6693.dshdeck.core.run.record.RunEvent
import com.meixu6693.dshdeck.mcp.McpServerState
import com.meixu6693.dshdeck.record.RunStore
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Uses the installed app's settings and computer server with locally created run data. */
@RunWith(AndroidJUnit4::class)
class PhoneHistoryDeviceTest {
    @Test fun phonePermissionControlsSavedHistoryAndTraceThroughTheRunningServer() {
        val app = ApplicationProvider.getApplicationContext<DeckApp>()
        val runtime = app.mcp
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val oldHistory = runtime.settings.historyEnabled.value
        val oldUsb = runtime.usb.enabled.value
        val conversation = app.conversations.newConversation()
        val record = RunStore(app).open("history-device-fixture")
        record.event(RunEvent.TaskStarted(1, "history-device-fixture", "fixture"))
        record.close()
        app.conversations.append(conversation, Turn("history-device-fixture", "Saved answer", "unverified", runId = record.runId))
        val trace = app.detailedTraces.store.start(record.runId)!!
        trace.event(RunEvent.ToolResult(2, 1, "phone_list_apps", "{\"ok\":true}", null, null))
        val client = OkHttpClient()
        try {
            runtime.settings.setHistoryEnabled(false)
            assertFalse(runtime.settings.historyEnabled.value)
            instrumentation.runOnMainSync { runtime.setUsbEnabled(true) }
            val port = runBlocking {
                withTimeout(15_000) { runtime.state.filterIsInstance<McpServerState.Listening>().first().port }
            }
            val token = runtime.usb.token()!!
            fun get(path: String, authenticated: Boolean = true): Pair<Int, JSONObject> {
                val request = Request.Builder().url("http://127.0.0.1:$port/api/v1$path")
                if (authenticated) request.header("Authorization", "Bearer $token")
                return client.newCall(request.build()).execute().use { it.code to JSONObject(it.body!!.string()) }
            }
            assertEquals(401, get("/history/conversations", false).first)
            assertEquals(403, get("/history/conversations").first)
            runtime.settings.setHistoryEnabled(true)
            assertTrue(runtime.settings.historyEnabled.value)
            assertTrue(get("").second.getBoolean("history_enabled"))
            val turns = get("/history/conversations/$conversation")
            assertEquals(200, turns.first)
            assertEquals(record.runId, turns.second.getJSONArray("turns").getJSONObject(0).getString("run_id"))
            val path = "/history/conversations/$conversation/runs/${record.runId}"
            val live = get(path).second
            assertTrue(live.getBoolean("recording"))
            assertTrue(live.getBoolean("trace_available"))
            assertTrue(live.getJSONArray("rows").length() > 0)
            app.detailedTraces.store.finish(trace)
            assertFalse(get(path).second.getBoolean("recording"))
            runtime.settings.setHistoryEnabled(false)
            assertFalse(runtime.settings.historyEnabled.value)
            assertEquals(403, get(path).first)
        } finally {
            app.detailedTraces.store.finish(trace)
            instrumentation.runOnMainSync {
                runtime.settings.setHistoryEnabled(oldHistory)
                runtime.setUsbEnabled(oldUsb)
            }
            app.conversations.delete(conversation)
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }
}
