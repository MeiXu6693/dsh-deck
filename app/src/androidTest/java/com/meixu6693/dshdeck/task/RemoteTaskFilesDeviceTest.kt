package com.meixu6693.dshdeck.task

import android.net.Uri
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.cap.sandbox.SandboxDirs
import com.meixu6693.dshdeck.cap.sandbox.WorkspaceKey
import com.meixu6693.dshdeck.core.agent.AttachmentLines
import com.meixu6693.dshdeck.core.remote.PendingUploads
import com.meixu6693.dshdeck.core.remote.RemoteTask
import com.meixu6693.dshdeck.mcp.McpServerState
import androidx.activity.ComponentActivity
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import com.meixu6693.dshdeck.cap.sandbox.AndroidSandbox
import com.meixu6693.dshdeck.cap.sandbox.SandboxState
import java.util.Base64
import java.util.UUID

/** Uses the production authenticated listener, task service, inbox and MediaStore with a scripted DSH client. */
@RunWith(AndroidJUnit4::class)
class RemoteTaskFilesDeviceTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun computerCanDownloadTheExactFileExportedByItsTurn() {
        val app = ApplicationProvider.getApplicationContext<DeckApp>()
        val usb = app.mcp.usb.enabled.value
        val conversation = "mcp-" + UUID.randomUUID()
        val agent = ScriptedAgent()
        val client = OkHttpClient()
        val csv = "SKU,数量\n".repeat(40_000).toByteArray()
        val args = InstrumentationRegistry.getArguments()
        val driverId = args.getString("browserDriver")?.let(UUID::fromString)
        val receipt = File(app.cacheDir, "desktop-file-test-$driverId")
        var usedConversation = conversation
        var exported: Uri? = null
        lateinit var export: AndroidSandbox
        try {
            testTasks.evalHooks.agent = { _, onShared ->
                export = AndroidSandbox(app, SandboxState.get(app), onShared)
                agent
            }
            receipt.delete()
            if (!usb) ui.runOnIdle { app.mcp.setUsbEnabled(true) }
            ui.waitUntil(20_000) { app.mcp.state.value is McpServerState.Listening }
            val port = (app.mcp.state.value as McpServerState.Listening).port
            fun request(path: String, body: JSONObject? = null, status: Int? = null): JSONObject {
                val builder = Request.Builder().url("http://127.0.0.1:$port/api/v1$path")
                    .header("Authorization", "Bearer " + app.mcp.usb.token()!!)
                if (body != null) builder.post(body.toString().toRequestBody("application/json".toMediaType()))
                return client.newCall(builder.build()).execute().use { response ->
                    val json = JSONObject(response.body!!.string())
                    if (status == null) assertTrue("$path -> $json", response.isSuccessful)
                    else assertEquals("$path -> $json", status, response.code)
                    json
                }
            }
            val task = if (driverId != null) {
                var submitted: RemoteTask? = null
                ui.waitUntil(120_000) {
                    submitted = app.remoteTasks.list(50).find { AttachmentLines.words(it.goal).endsWith(driverId.toString()) }
                    submitted != null
                }
                checkNotNull(submitted).also { usedConversation = it.conversation }.id
            } else {
                val id = request("/uploads", JSONObject().put("size", csv.size).put("name", "清单.csv")).getString("upload_id")
                for (pos in csv.indices step PendingUploads.CHUNK_BYTES) {
                    val part = csv.copyOfRange(pos, minOf(csv.size, pos + PendingUploads.CHUNK_BYTES))
                    request("/uploads/$id", JSONObject().put("offset", pos).put("data", Base64.getEncoder().encodeToString(part)))
                }
                val requestId = UUID.randomUUID().toString()
                val body = JSONObject().put("goal", "请导出附件").put("conversation", conversation)
                    .put("request_id", requestId).put("attachments", JSONArray().put(id))
                val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
                try {
                    val results = pool.invokeAll(List(2) {
                        java.util.concurrent.Callable { request("/tasks", body).getString("task_id") }
                    })
                    assertEquals(listOf(requestId, requestId), results.map { it.get() })
                } finally { pool.shutdownNow() }
                request("/tasks", JSONObject(body.toString()).put("attachments", JSONArray()), 409)
                request("/tasks", JSONObject(body.toString()).put("attachments", JSONArray().put(UUID.randomUUID().toString())), 409)
                requestId
            }
            val inputs = AttachmentLines.parse(app.remoteTasks.get(task)!!.goal).files
            val input = inputs.first().first
            val workspace = SandboxDirs(app).workspace(WorkspaceKey.Conversation(usedConversation))
            assertArrayEquals(csv, File(workspace, input.removePrefix("/workspace/")).readBytes())
            if (driverId != null) {
                assertEquals(2, inputs.size)
                val png = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGNwyzvxHwAE9gJ8c7jPEgAAAABJRU5ErkJggg==")
                val pasted = File(workspace, inputs[1].first.removePrefix("/workspace/")).readBytes()
                assertArrayEquals(png, pasted)
                val bitmap = android.graphics.BitmapFactory.decodeByteArray(pasted, 0, pasted.size)
                assertNotNull("Pasted attachment must decode as an image", bitmap)
                assertEquals(1, bitmap.width)
                bitmap.recycle()
            }
            agent.awaitCall()
            // The DSH client produces the file. Exercise the real workspace gate, export and task receipt.
            agent.step {
                export.share(File(workspace, input.removePrefix("/workspace/")), "核对结果.csv")
            }
            val reply = agent.awaitCall()
            assertTrue("File export failed: " + reply.result, app.remoteTasks.get(task)!!.files.isNotEmpty())
            agent.answer("文件已经导出")
            ui.waitUntil(30_000) { request("/tasks/$task").getString("status") == "done" }
            val file = request("/tasks/$task").getJSONArray("files").getJSONObject(0)
            val result = ByteArrayOutputStream()
            while (result.size() < file.getLong("size")) {
                val part = request("/tasks/$task/files/" + file.getString("id") + "?offset=" + result.size())
                val bytes = Base64.getDecoder().decode(part.getString("data"))
                assertTrue(bytes.isNotEmpty())
                result.write(bytes)
            }
            assertArrayEquals(csv, result.toByteArray())
            ui.waitUntil(20_000) { app.conversations.records(usedConversation).any { it.second.isNotEmpty() } }
            exported = Uri.parse(app.conversations.records(usedConversation).last().second.first().uri)
            if (driverId != null) ui.waitUntil(120_000) { receipt.exists() }
        } finally {
            if (!usb) ui.runOnIdle { app.mcp.setUsbEnabled(false) }
            testTasks.evalHooks.agent = null
            receipt.delete()
            exported?.let { app.contentResolver.delete(it, null, null) }
            app.conversations.delete(usedConversation)
            SandboxDirs(app).workspace(WorkspaceKey.Conversation(usedConversation)).deleteRecursively()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdown()
        }
    }
}
