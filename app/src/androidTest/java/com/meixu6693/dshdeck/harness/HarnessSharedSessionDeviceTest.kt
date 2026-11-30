package com.meixu6693.dshdeck.harness

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.meixu6693.dshdeck.DeckApp
import com.meixu6693.dshdeck.cap.phone.a11y.DeviceSupport
import com.meixu6693.dshdeck.cap.sandbox.AndroidSandbox
import com.meixu6693.dshdeck.cap.sandbox.SandboxSmokeTest
import com.meixu6693.dshdeck.cap.sandbox.WorkspaceKey
import com.meixu6693.dshdeck.core.agent.AttachmentLines
import com.meixu6693.dshdeck.core.agent.ExternalTurn
import com.meixu6693.dshdeck.core.agent.TaskState
import com.meixu6693.dshdeck.core.agent.Turn
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus
import com.meixu6693.dshdeck.core.model.ToolSpec
import com.meixu6693.dshdeck.core.safety.gate.ConfirmationRequest
import com.meixu6693.dshdeck.core.screen.uistate.ActionResult
import com.meixu6693.dshdeck.core.screen.uistate.ScreenSnapshot
import com.meixu6693.dshdeck.core.tool.ToolExecution
import java.net.InetAddress
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HarnessSharedSessionDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun simultaneousProjectsKeepTheirOwnPhoneResults() = runBlocking {
        check(context.packageName.endsWith(".harness")) { "Use the dedicated Harness test APK" }
        val runtime = checkNotNull(HarnessRuntime(context).active()) { "Install the signed runtime before this test" }
        val dirs = SandboxSmokeTest.prepareTestSandbox()
        val sandbox = AndroidSandbox(dirs, { SandboxStatus.Ready(network = true) }, { emptyList() })
        val screen = AtomicInteger()
        val projects = listOf(Probe(screen), Probe(screen))
        val model = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val body = request.body.readUtf8()
                    val project = projects.single { it.prompt in body }
                    val other = projects.single { it !== project }
                    check(other.phoneResult !in body)
                    check(other.fileContents.none { it in body })
                    check(project.paths.all { it in body })
                    val unread = project.fileContents.indexOfFirst { it !in body }
                    return when {
                        unread >= 0 -> tool("read", buildJsonObject { put("file_path", project.paths[unread]) })
                        project.phoneResult !in body -> tool("mcp__deck_phone__probe")
                        else -> message(project.answer)
                    }
                }
            }
            start(InetAddress.getByName("127.0.0.1"), 0)
        }
        val host = HarnessSdkSessionHost.get(context)
        val configuration = HarnessSdkSessionHost.Configuration(
            runtime,
            HarnessProvider.DeepSeek,
            mapOf("DEEPSEEK_API_KEY" to "dsh-test-key", "DEEPSEEK_BASE_URL" to "http://127.0.0.1:${model.port}"),
            "workspace-write",
            model = "deepseek-chat",
        )
        try {
            val results = projects.map { project ->
                val directory = dirs.workspace(project.workspace).apply { mkdirs() }
                val inbox = directory.resolve("inbox").apply { mkdirs() }
                project.names.zip(project.fileContents).forEach { (name, contents) ->
                    inbox.resolve(name).writeText(contents)
                }
                project.paths = project.names.map { "/workspace/${directory.name}/inbox/$it" }
                async { host.run(sandbox, configuration, project.workspace.wire, "/workspace/${directory.name}", project.id, project.withAttachments) }
            }.awaitAll()
            assertEquals(projects.map { it.answer }, results.map { (it as TaskState.Succeeded).answer })
            assertEquals(listOf(1, 1), projects.map { it.calls.get() })
        } finally {
            withContext(NonCancellable) {
                assertTrue(host.stopIfIdle())
                model.shutdown()
            }
        }
    }

    @Test
    fun actualBackgroundTapReturnsToItsHarnessSessionAndKeepsMainFocus() = runBlocking {
        check(context.packageName.endsWith(".harness"))
        val runtime = checkNotNull(HarnessRuntime(context).active())
        val dirs = SandboxSmokeTest.prepareTestSandbox()
        val sandbox = AndroidSandbox(dirs, { SandboxStatus.Ready(network = true) }, { emptyList() })
        val agent = DeviceSupport.newAgent()
        val shell = DeviceSupport.shell()
        val fixture = InstrumentationRegistry.getInstrumentation().context.packageName
        val id = UUID.randomUUID().toString()
        val workspace = WorkspaceKey.Project("screen-probe-$id")
        val directory = dirs.workspace(workspace).apply { mkdirs() }
        val expected = "verified-real-background-screen-$id"
        val requests = AtomicInteger()
        val model = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val body = request.body.readUtf8()
                    val requestNumber = requests.incrementAndGet()
                    return when {
                        requestNumber == 1 -> tool("mcp__deck_phone__screen_probe")
                        expected in body -> message(expected)
                        else -> message("controlled-screen-probe-failed")
                    }
                }
            }
            start(InetAddress.getByName("127.0.0.1"), 0)
        }
        val host = HarnessSdkSessionHost.get(context)
        val configuration = HarnessSdkSessionHost.Configuration(
            runtime, HarnessProvider.DeepSeek,
            mapOf("DEEPSEEK_API_KEY" to "dsh-test-key", "DEEPSEEK_BASE_URL" to "http://127.0.0.1:${model.port}"),
            "workspace-write",
            model = "deepseek-chat",
        )
        var called = false
        var toolFailure: Throwable? = null
        val turn = object : ExternalTurn {
            override val prompt = "Run the controlled foreground and background screen probe."
            override val tools = listOf(ToolSpec("screen_probe", "Read and tap a controlled Android page.",
                """{"type":"object","properties":{}}"""))
            override fun preview(text: String) = Unit
            override suspend fun approve(request: ConfirmationRequest) = false
            override suspend fun call(name: String, arguments: JsonObject): ToolExecution =
                runCatching { probe(name) }.onFailure { toolFailure = it }.getOrThrow()

            private suspend fun probe(name: String): ToolExecution {
                check(name == "screen_probe" && !called)
                called = true
                DeviceSupport.sh("am start -W -a android.settings.SETTINGS")
                val main = withTimeout(5_000) {
                    while (true) {
                        val state = DeviceSupport.mainScreenState(shell)
                        if ("focusedApp=com.android.settings/" in state) return@withTimeout state
                        delay(100)
                    }
                    @Suppress("UNREACHABLE_CODE") error("Main screen was unavailable")
                }
                val screen = agent.screen
                suspend fun find(label: String): ScreenSnapshot = withTimeout(5_000) {
                    while (true) {
                        val snapshot = screen.snapshot()
                        if (snapshot.packageName == fixture && snapshot.elements.any { it.name.equals(label, ignoreCase = true) }) {
                            return@withTimeout snapshot
                        }
                        delay(100)
                    }
                    @Suppress("UNREACHABLE_CODE") error("Probe result was unavailable")
                }
                val opened = screen.openLink(null, "deck-harness-probe://controlled/tap", fixture)
                check(opened is ActionResult.Ok) { "$opened" }
                val start = find("Mark probe")
                assertEquals(main, DeviceSupport.mainScreenState(shell))
                val button = start.elements.single { it.name.equals("Mark probe", ignoreCase = true) && it.clickable }
                val recoverySession = UUID.randomUUID().toString()
                val actualCalls = ArrayList<String>()
                val recoveryTurn = object : ExternalTurn by this {
                    override val tools = listOf("phone_tap", "phone_observe").map { name ->
                        ToolSpec(name, "Controlled Android ${name.removePrefix("phone_")}", """{"type":"object","properties":{}}""")
                    }

                    override suspend fun call(name: String, arguments: JsonObject): ToolExecution {
                        actualCalls += name
                        if (name == "phone_tap") check(screen.tapRef(button.ref, start.snapshotId) is ActionResult.Ok)
                        val page = if (name == "phone_observe") find("Harness probe marked") else null
                        return ToolExecution(buildJsonObject {
                            put("ok", true)
                            page?.let { put("currentApp", it.packageName); put("marker", "Harness probe marked") }
                        })
                    }
                }
                try {
                    val argument = JsonObject(emptyMap())
                    HarnessPhoneRecovery(context, recoverySession, recoveryTurn).call("phone_tap", argument)
                    // Replace the execution context after tapping, before any readback.
                    val restored = HarnessPhoneRecovery(context, recoverySession, recoveryTurn)
                    assertTrue(restored.needsReadback)
                    val result = restored.call("phone_tap", argument)
                    assertEquals("phone_recovery_inspected", result.content.field("error"))
                    assertEquals("Harness probe marked", result.content.field("marker"))
                    val rejected = restored.call("phone_tap", argument)
                    assertEquals("phone_recovery_needs_user", rejected.content.field("error"))
                    assertEquals(listOf("phone_tap", "phone_observe"), actualCalls)
                } finally {
                    context.getSharedPreferences("harness-phone-actions", Context.MODE_PRIVATE)
                        .edit().remove(recoverySession).commit()
                }
                assertTrue(checkNotNull(screen.screenshotPng()).isNotEmpty())
                assertEquals(main, DeviceSupport.mainScreenState(shell))
                return ToolExecution(buildJsonObject { put("marker", expected) })
            }
        }
        try {
            val result = withTimeout(35_000) {
                host.run(sandbox, configuration, workspace.wire, "/workspace/${directory.name}", id, turn)
            }
            assertTrue(called)
            toolFailure?.let { throw AssertionError("Android screen probe failed", it) }
            assertEquals(expected, (result as TaskState.Succeeded).answer)
        } finally {
            withContext(NonCancellable) {
                agent.release()
                assertTrue(host.stopIfIdle())
                model.shutdown()
                DeviceSupport.sh("am start -W -n ${context.packageName}/com.meixu6693.dshdeck.ui.MainActivity")
            }
        }
    }

    @Test
    fun coldScheduleAttachesToTheProductionPhoneExecutor() = runBlocking { runColdSchedule(newSession = false) }

    @Test
    fun scheduleCreatedSessionCanBeReopenedInItsOriginalProject() = runBlocking { runColdSchedule(newSession = true) }

    private suspend fun runColdSchedule(newSession: Boolean) {
        val runtime = checkNotNull(HarnessRuntime(context).active())
        val dirs = SandboxSmokeTest.prepareTestSandbox()
        val sandbox = AndroidSandbox(dirs, { SandboxStatus.Ready(network = true) }, { emptyList() })
        val app = context.applicationContext as DeckApp
        val store = app.conversations
        val conversation = store.newConversation()
        val project = if (newSession) app.projects.create("DSH scheduled probe $conversation", harness = true).getOrThrow() else null
        val workspace = project?.let { WorkspaceKey.Project(it.id) } ?: WorkspaceKey.Conversation(conversation)
        val directory = dirs.workspace(workspace).apply { mkdirs() }
        val session = harnessSessionId(conversation, workspace)
        val title = "Cold phone schedule $conversation"
        val expected = "scheduled-phone-result-$conversation"
        val scheduledPrompt = "Read actual installed apps for $conversation."
        val requests = AtomicInteger()
        val model = MockWebServer().apply {
            dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val body = request.body.readUtf8()
                    return when (requests.getAndIncrement()) {
                        0 -> {
                            val due = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)
                                .format(Instant.now().plusSeconds(18))
                            tool("schedule_create", buildJsonObject {
                                put("title", title)
                                put("prompt", scheduledPrompt)
                                put("rrule", "DTSTART:$due\nRRULE:FREQ=DAILY;COUNT=1")
                                put("target", if (newSession) "new_once" else "this_session")
                            })
                        }
                        1 -> if ("invalid_rule" in body || "internal_error" in body) message("schedule-create-failed")
                            else message("schedule-created")
                        2 -> if (scheduledPrompt in body && "mcp__deck_phone__phone_list_apps" in body) {
                            tool("mcp__deck_phone__phone_list_apps")
                        } else message("scheduled-prompt-or-phone-schema-missing")
                        3 -> if ("com.android.settings" in body && "\\\"apps\\\"" in body) message(expected)
                            else message("actual-phone-tool-result-missing")
                        4 -> if (expected in body) message("reopened-scheduled-session") else message("scheduled-result-missing")
                        else -> message("unexpected-model-request")
                    }
                }
            }
            start(InetAddress.getByName("127.0.0.1"), 0)
        }
        val host = HarnessSdkSessionHost.get(context)
        val configuration = HarnessSdkSessionHost.Configuration(
            runtime, HarnessProvider.DeepSeek,
            mapOf("DEEPSEEK_API_KEY" to "dsh-test-key", "DEEPSEEK_BASE_URL" to "http://127.0.0.1:${model.port}"),
            "workspace-write",
            model = "deepseek-chat",
        )
        val turn = object : ExternalTurn {
            override val prompt = "Create the controlled schedule $conversation."
            override val tools = emptyList<ToolSpec>()
            override fun preview(text: String) = Unit
            override suspend fun approve(request: ConfirmationRequest) = false
            override suspend fun call(name: String, arguments: JsonObject): ToolExecution =
                error("Foreground chat handled a scheduled phone tool")
        }
        var createdConversation: String? = null
        try {
            if (project != null) assertTrue(store.setProject(conversation, project.id))
            store.append(conversation, Turn(turn.prompt, "", "ok"))
            assertEquals(conversation, findHarnessConversation(context, session))
            val created = host.run(sandbox, configuration, workspace.wire, "/workspace/${directory.name}", session, turn)
            assertEquals("schedule-created", (created as TaskState.Succeeded).answer)
            assertTrue(host.stopIfIdle())
            val deliveredSession = host.withControl(sandbox, configuration) { control ->
                val task = loadSchedules(control).single { it.title == title }
                try {
                    val outcome = withTimeout(75_000) {
                        var result: Pair<HarnessSchedule, JsonObject>? = null
                        while (result == null) {
                            val updated = loadSchedules(control).single { it.id == task.id }
                            val receipt = updated.receipt
                            if (receipt != null) {
                                assertEquals(newSession, session != receipt.session)
                                val current = control.scheduleOutcome(receipt.session, receipt.message)
                                if (current.field("status") != "delivered") result = updated to current
                            }
                            if (result == null) delay(200)
                        }
                        result
                    }
                    assertEquals("completed", outcome.second.field("status"))
                    assertEquals(expected, outcome.second.field("answer"))
                    assertEquals(4, requests.get())
                    val target = checkNotNull(outcome.first.receipt).session
                    if (newSession) {
                        val linked = checkNotNull(resolveScheduledConversation(context, outcome.first, control))
                        createdConversation = linked
                        assertEquals(project?.id, store.projectId(linked))
                        assertEquals(workspace, app.workspaceResolver.resolve(linked))
                        assertEquals(target, HarnessConversationLinks(context).session(linked, workspace))
                    }
                    target
                } finally {
                    withContext(NonCancellable) { control.deleteSchedule(task.id, null) }
                }
            }
            if (newSession) {
                val reopened = host.run(sandbox, configuration, workspace.wire, "/workspace/${directory.name}", deliveredSession,
                    object : ExternalTurn by turn { override val prompt = "Resume the scheduled probe." })
                assertTrue("Scheduled session could not resume: $reopened", reopened is TaskState.Succeeded)
                assertEquals("reopened-scheduled-session", (reopened as TaskState.Succeeded).answer)
            }
        } finally {
            withContext(NonCancellable) {
                withTimeout(10_000) { while (!host.stopIfIdle()) delay(200) }
                model.shutdown()
                store.delete(conversation)
                createdConversation?.let { store.delete(it) }
                project?.let { app.projects.delete(it.id) }
                directory.deleteRecursively()
            }
        }
    }

    @Test
    fun runtimeActivationWaitsForAnActiveHostUser() = runBlocking {
        val runtime = checkNotNull(HarnessRuntime(context).active())
        val dirs = SandboxSmokeTest.prepareTestSandbox()
        val sandbox = AndroidSandbox(dirs, { SandboxStatus.Ready(network = true) }, { emptyList() })
        val host = HarnessSdkSessionHost.get(context)
        val configuration = HarnessSdkSessionHost.Configuration(
            runtime, HarnessProvider.DeepSeek, mapOf("DEEPSEEK_API_KEY" to "dsh-test-key",
                "DEEPSEEK_BASE_URL" to "http://127.0.0.1:9"), "workspace-write",
            model = "deepseek-chat",
        )
        val usingHost = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        try {
            val user = async {
                host.withControl(sandbox, configuration) {
                    usingHost.complete(Unit)
                    release.await()
                }
            }
            withTimeout(20_000) { usingHost.await() }
            val activeChange = async { host.changeRuntime { "activated" } }
            delay(750)
            assertFalse(activeChange.isCompleted)
            release.complete(Unit)
            withTimeout(15_000) {
                user.await()
                assertEquals("activated", activeChange.await())
            }
        } finally {
            release.complete(Unit)
            withContext(NonCancellable) { assertTrue(host.stopIfIdle()) }
        }
    }

    private class Probe(private val screen: AtomicInteger) : ExternalTurn {
        val id = UUID.randomUUID().toString()
        val workspace = WorkspaceKey.Project("shared-probe-$id")
        override val prompt = "Project marker: $id"
        val names = listOf("shared file.txt", "source (2).txt")
        val fileContents = listOf("First attachment from $id", "Second attachment from $id")
        lateinit var paths: List<String>
        val withAttachments = object : ExternalTurn by this {
            override val prompt = AttachmentLines.composeBytes(
                this@Probe.prompt,
                names.zip(fileContents).map { (name, contents) -> "/workspace/inbox/$name" to contents.toByteArray().size.toLong() },
            )
        }
        val phoneResult = "Android-result-$id"
        val answer = "Harness-reply-$id"
        val calls = AtomicInteger()
        override val tools = listOf(ToolSpec("probe", "Read the Android project marker.", """{"type":"object","properties":{}}"""))
        override fun preview(text: String) = Unit
        override suspend fun approve(request: ConfirmationRequest) = false
        override suspend fun call(name: String, arguments: JsonObject): ToolExecution {
            check(name == "probe")
            try {
                check(screen.incrementAndGet() == 1) { "Concurrent phone actions used the background screen" }
                delay(150)
                calls.incrementAndGet()
                return ToolExecution(buildJsonObject { put("ok", true); put("marker", phoneResult) })
            } finally {
                screen.decrementAndGet()
            }
        }
    }

    private fun message(text: String) = reply(
        buildJsonObject { put("type", "text"); put("text", "") },
        buildJsonObject { put("type", "text_delta"); put("text", text) },
        "end_turn",
    )

    private fun tool(name: String, arguments: JsonObject = buildJsonObject {}) = reply(
        buildJsonObject {
            put("type", "tool_use")
            put("id", "toolu_${UUID.randomUUID().toString().replace("-", "")}")
            put("name", name)
            putJsonObject("input") {}
        },
        buildJsonObject { put("type", "input_json_delta"); put("partial_json", arguments.toString()) },
        "tool_use",
    )

    private fun reply(block: JsonObject, delta: JsonObject, reason: String): MockResponse {
        val frames = """
            {"type":"message_start","message":{"id":"msg_${UUID.randomUUID()}","type":"message","role":"assistant","model":"deepseek-v4-flash","content":[],"stop_reason":null,"usage":{"input_tokens":100,"output_tokens":0}}}
            {"type":"content_block_start","index":0,"content_block":$block}
            {"type":"content_block_delta","index":0,"delta":$delta}
            {"type":"content_block_stop","index":0}
            {"type":"message_delta","delta":{"stop_reason":"$reason","stop_sequence":null},"usage":{"output_tokens":10}}
            {"type":"message_stop"}
        """.trimIndent().lines()
        val body = frames.joinToString(separator = "") {
            "event: ${Json.parseToJsonElement(it).jsonObject["type"]!!.jsonPrimitive.content}\ndata: $it\n\n"
        }
        return MockResponse().setHeader("Content-Type", "text/event-stream").setBody(body)
    }
}
