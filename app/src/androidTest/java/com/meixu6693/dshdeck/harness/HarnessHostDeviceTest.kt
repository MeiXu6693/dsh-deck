package com.meixu6693.dshdeck.harness

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.meixu6693.dshdeck.cap.sandbox.AndroidSandbox
import com.meixu6693.dshdeck.cap.sandbox.SandboxSmokeTest
import com.meixu6693.dshdeck.cap.sandbox.WorkspaceKey
import com.meixu6693.dshdeck.core.agent.ExternalTurn
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus
import com.meixu6693.dshdeck.core.harness.AcpClient
import com.meixu6693.dshdeck.core.harness.LocalPhoneMcp
import com.meixu6693.dshdeck.core.model.ToolSpec
import com.meixu6693.dshdeck.core.safety.gate.ConfirmationRequest
import com.meixu6693.dshdeck.core.tool.ToolExecution
import java.io.File
import java.net.InetAddress
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class HarnessHostDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val sessionId = UUID.randomUUID().toString()
    private val key = WorkspaceKey.Project("host-probe-$sessionId")
    private val calls = AtomicInteger()
    private val response = "probe-complete-$sessionId"
    private val skillBody = "project-skill-$sessionId"
    private val scriptResult = "skill-script-$sessionId"
    private val shellEvidence = AtomicReference<ShellEvidence>()
    private enum class ShellEvidence { Executed, BackendUnavailable, UnexpectedFailure }
    private val toolResult = "phone-mcp-$sessionId"
    private val manualResult = "manual-run-$sessionId"

    @Test
    fun coldScheduleResumesWithProjectSkillAndFreshPhoneMcp() = runBlocking {
        check(context.packageName.endsWith(".harness")) { "Use the dedicated Harness test APK" }
        val args = InstrumentationRegistry.getArguments()
        val runtimeStore = HarnessRuntime(context)
        val freshInstall = !runtimeStore.installed
        val migration = args.getString("verifyRuntimeMigration") == "true"
        check(!migration || !freshInstall) { "Install the signed source runtime before testing migration" }
        if (freshInstall) {
            val bundle = File(context.cacheDir, "harness-probe-runtime.zip")
            check(bundle.isFile) { "Stage the signed runtime in cache/harness-probe-runtime.zip" }
            runtimeStore.install(Uri.fromFile(bundle))
        }
        val source = checkNotNull(runtimeStore.activeIdentity)
        val expectedVersion = args.getString("expectedRuntimeVersion") ?: "0.2.2-rc.5"
        val expectedDigest = args.getString("expectedRuntimeDigest")
        check(!migration || expectedDigest != null) { "Specify the target's signed runtime digest for migration" }

        fun attestSelectedRuntime() {
            assertEquals(expectedVersion, runtimeStore.activeVersion)
            if (expectedDigest == null) return
            assertEquals(expectedDigest, runtimeStore.active()?.name)
            instrumentation.sendStatus(2, Bundle().apply {
                putString("verifiedRuntimeVersion", expectedVersion)
                putString("verifiedPayloadSha256", expectedDigest)
                putString("initializedSignedRuntime", freshInstall.toString())
            })
        }
        if (!migration) attestSelectedRuntime()
        val dirs = SandboxSmokeTest.prepareTestSandbox()
        val library = HarnessSkillLibrary(context, dirs)
        val skillDir = File(dirs.workspace(key), ".dsh/skills/host-probe")
        val archive = File.createTempFile("harness-skill-probe-", ".zip", context.cacheDir)
        // Android has no /bin/sh; the host shell resolves a script shebang outside PRoot.
        val script = "#!/system/bin/sh\ncd \"$(dirname \"\$0\")/..\"\ncat references/guide.txt\n"
        val asset = byteArrayOf(0, -8, 127, 0, 22)
        val markdown = "---\r\nname: host-probe\r\ndescription: Read the Android host probe project instructions.\r\n---\r\n" +
            "$skillBody\r\nSee [the guide](references/guide.txt) and run [the script](scripts/check).\r\n"
        try {
            ZipArchiveOutputStream(archive).use { zip ->
                val fixture = mapOf(
                    "SKILL.md" to markdown.toByteArray(),
                    "scripts/check" to script.toByteArray(),
                    "references/guide.txt" to scriptResult.toByteArray(),
                    "assets/template" to asset,
                )
                fixture.forEach { (path, bytes) ->
                    zip.putArchiveEntry(ZipArchiveEntry("host-probe/$path").apply {
                        unixMode = if (path == "scripts/check") 0x81ED else 0x81A4
                    })
                    zip.write(bytes)
                    zip.closeArchiveEntry()
                }
            }
            library.prepareImport(key, Uri.fromFile(archive)).use { draft ->
                assertFalse(skillDir.exists())
                assertTrue(draft.changes.any { it.path == "assets/template" })
                library.confirm(draft)
            }
            val installed = library.installed(key, "host-probe")
            assertEquals(markdown, installed.contents.markdown)
            assertArrayEquals(asset, skillDir.resolve("assets/template").readBytes())
            assertEquals(0x49, installed.contents.entries.getValue("scripts/check").executeBits)
            assertEquals(listOf("host-probe"), library.list(key))
            assertFalse("Project skill was found in a different workspace", "host-probe" in library.list(WorkspaceKey.Project("isolated-$sessionId")))
            library.prepareEdit(key, installed, markdown + "\r\nReviewed change.\r\n").use { draft ->
                assertEquals(listOf("SKILL.md"), draft.changes.map { it.path })
                assertEquals(markdown, skillDir.resolve("SKILL.md").readText())
                skillDir.resolve("SKILL.md").appendText("Concurrent edit.\r\n")
                assertThrows(HarnessSkillLibrary.Changed::class.java) { runBlocking { library.confirm(draft) } }
            }
            library.prepareEdit(key, library.installed(key, "host-probe"), markdown).use { library.confirm(it) }
            assertArrayEquals(asset, skillDir.resolve("assets/template").readBytes())
        } finally {
            archive.delete()
        }
        val sandbox = AndroidSandbox(dirs, { SandboxStatus.Ready(network = true) }, { emptyList() })
        val scriptInProject = sandbox.run(key.wire, listOf("/bin/sh", ".dsh/skills/host-probe/scripts/check"),
            "/workspace", 20_000) {}
        assertEquals(scriptInProject.output, 0, scriptInProject.exitCode)
        assertEquals(scriptResult, scriptInProject.output.trim())
        val alarms = context.getSystemService(AlarmManager::class.java)
        check(alarms.canScheduleExactAlarms()) { "Grant the test APK exact alarm access" }
        val action = "${context.packageName}.HOST_PROBE.$sessionId"
        val fired = CompletableDeferred<Unit>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { fired.complete(Unit) }
        }
        context.registerReceiver(receiver, IntentFilter(action), Context.RECEIVER_NOT_EXPORTED)
        val pending = PendingIntent.getBroadcast(context, 0, Intent(action).setPackage(context.packageName), PendingIntent.FLAG_IMMUTABLE)
        val events = Channel<JsonObject>(Channel.UNLIMITED)
        val stderr = StringBuilder()
        val model = MockWebServer()
        model.dispatcher = probeModel()
        model.start(InetAddress.getByName("127.0.0.1"), 0)
        val testScope = this

        suspend fun launchHost(expectPhone: Boolean, block: suspend (AcpClient, HarnessHostControl) -> Unit) {
            val turn = object : ExternalTurn {
                override val prompt = ""
                override val tools = listOf(ToolSpec("probe", "Read a marker from Android.", """{"type":"object","properties":{}}"""))
                override fun preview(text: String) = Unit
                override suspend fun approve(request: ConfirmationRequest) = false
                override suspend fun call(name: String, arguments: JsonObject): ToolExecution {
                    check(expectPhone && name == "probe")
                    calls.incrementAndGet()
                    return ToolExecution(buildJsonObject { put("ok", true); put("marker", toolResult) })
                }
            }
            LocalPhoneMcp(turn, testScope).use { mcp ->
                val authorization = mcp.descriptor["headers"]!!.jsonArray.single().jsonObject["value"]!!.jsonPrimitive.content
                val env = mapOf(
                    "DEEPSEEK_API_KEY" to "dsh-test-key",
                    "DEEPSEEK_BASE_URL" to "http://127.0.0.1:${model.port}",
                    "DECK_PHONE_MCP_URL" to mcp.descriptor["url"]!!.jsonPrimitive.content,
                    "DECK_PHONE_MCP_AUTH" to authorization,
                )
                val host = HarnessHost(context, sandbox, checkNotNull(runtimeStore.active()))
                host.open(key.wire, "", env, HarnessHost.Profile.Sdk).use { process ->
                    val drain = thread(isDaemon = true) {
                        runCatching {
                            process.stderr.bufferedReader().useLines { lines ->
                                lines.forEach { synchronized(stderr) {
                                    if (stderr.length < 8000) stderr.appendLine(it)
                                } }
                            }
                        }
                    }
                    try {
                        AcpClient(testScope, process.stdout, process.stdin, {}, { JsonObject(emptyMap()) },
                            notification = { method, params -> if (method == "session.event") events.trySend(params) },
                        ).use { rpc ->
                            rpc.request("initialize", buildJsonObject {
                                put("cwd", "/workspace")
                                put("provider", "deepseek-official")
                                put("model", "deepseek-v4-flash")
                            }, timeoutMs = 150_000)
                            block(rpc, checkNotNull(process.control))
                            rpc.request("shutdown")
                            rpc.awaitDisconnect(20_000)
                        }
                    } finally {
                        drain.join(250)
                    }
                }
            }
        }

        suspend fun task(control: HarnessHostControl, status: String, title: String): JsonObject = withTimeout(25_000L) {
            while (true) {
                val task = control.schedules().firstOrNull {
                    it["status"]?.jsonPrimitive?.content == status &&
                        it["title"]?.jsonPrimitive?.content == title &&
                        it["target"]?.jsonObject?.get("sessionId")?.jsonPrimitive?.content == sessionId
                }
                if (task != null) return@withTimeout task
                delay(100)
            }
            @Suppress("UNREACHABLE_CODE")
            error("unreachable")
        }

        try {
            var due = 0L
            launchHost(expectPhone = false) { rpc, control ->
                rpc.request("session/prompt", buildJsonObject {
                    put("sessionId", sessionId)
                    putJsonArray("contentBlocks") {
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", "Create the requested once-only Android test in this project session.")
                        })
                    }
                }, timeoutMs = 90_000)
                waitSession(rpc)
                val created = task(control, "active", "Android host probe")
                val taskId = created["id"]!!.jsonPrimitive.content
                val paused = control.setScheduleActive(taskId, false, created["updatedAt"]?.jsonPrimitive?.content)
                assertEquals("paused", paused["status"]!!.jsonPrimitive.content)
                val entry = control.setScheduleActive(taskId, true, paused["updatedAt"]?.jsonPrimitive?.content)
                assertEquals("active", entry["status"]!!.jsonPrimitive.content)
                due = Instant.parse(entry["scheduledAt"]!!.jsonPrimitive.content).toEpochMilli()
                assertTrue(due > System.currentTimeMillis())
            }
            assertEquals(0, calls.get())
            if (migration) {
                val bundle = File(context.cacheDir, "harness-probe-migration.zip")
                check(bundle.isFile) { "Stage the signed candidate in cache/harness-probe-migration.zip" }
                val target = HarnessRuntimeIdentity(expectedVersion, checkNotNull(expectedDigest))
                check(target != source) { "Migration requires separate source and target runtime payloads" }
                val trial = ApprovedHarnessRelease(
                    channel = "latest", runtimeVersion = target.version, payloadSha256 = target.payloadSha256,
                    bundleUrl = "", bundleSha256 = "", bundleBytes = bundle.length(), apkVersionCode = 0,
                    apkSha256 = "", minSdk = android.os.Build.VERSION.SDK_INT, abi = android.os.Build.SUPPORTED_ABIS.first(),
                    compatibleFrom = listOf(source),
                )
                runtimeStore.install(Uri.fromFile(bundle), approved = trial)
                attestSelectedRuntime()
            }
            while (events.tryReceive().isSuccess) Unit
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, due + 1_000, pending)
            withTimeout(150_000) { fired.await() }
            launchHost(expectPhone = true) { rpc, control ->
                rpc.request("session/resume", session())
                val ended = task(control, "ended", "Android host probe")
                assertTrue(control.sessions().any { it["id"]?.jsonPrimitive?.content == sessionId })
                assertEquals(sessionId, ended["lastDelivery"]!!.jsonObject["targetSessionId"]!!.jsonPrimitive.content)
                waitSession(rpc)
                val delivered = mutableListOf<JsonObject>()
                while (true) delivered.add(events.tryReceive().getOrNull() ?: break)
                assertEquals(1, calls.get())
                val sessionEvents = delivered.filter { it["sessionId"]?.jsonPrimitive?.content == sessionId }
                    .map { it["event"]!!.jsonObject }
                assertTrue(sessionEvents.any {
                    it["type"]?.jsonPrimitive?.content == "assistant/message" && response in it.toString()
                })
                val terminal = sessionEvents.last { it["type"]?.jsonPrimitive?.content == "turn/end" }
                assertEquals("completed", terminal["data"]!!.jsonObject["reason"]!!.jsonObject["kind"]!!.jsonPrimitive.content)
                val deliveryMessage = ended["lastDelivery"]!!.jsonObject["messageId"]!!.jsonPrimitive.content
                val outcome = control.scheduleOutcome(sessionId, deliveryMessage)
                assertEquals(JsonPrimitive("completed"), outcome["status"])
                assertEquals(JsonPrimitive(response), outcome["answer"])

                rpc.request("session/prompt", buildJsonObject {
                    put("sessionId", sessionId)
                    putJsonArray("contentBlocks") {
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", "Create a future Android schedule for manual testing.")
                        })
                    }
                }, timeoutMs = 90_000)
                waitSession(rpc)
                val manual = task(control, "active", "Android manual probe")
                val taskId = manual["id"]!!.jsonPrimitive.content
                try {
                    val receipt = control.runSchedule(taskId)
                    assertEquals(manual["scheduledAt"], receipt["scheduledAt"])
                    assertEquals(sessionId, receipt["lastDelivery"]!!.jsonObject["targetSessionId"]!!.jsonPrimitive.content)
                    waitSession(rpc)
                    val results = generateSequence { events.tryReceive().getOrNull() }
                        .filter { it["sessionId"]?.jsonPrimitive?.content == sessionId }
                        .map { it["event"]!!.jsonObject }.toList()
                    assertTrue(results.any { it["type"]?.jsonPrimitive?.content == "assistant/message" &&
                        manualResult in it.toString() })
                } finally {
                    val saved = control.schedules().single { it["id"]?.jsonPrimitive?.content == taskId }
                    val deleted = control.deleteSchedule(taskId, saved["updatedAt"]?.jsonPrimitive?.content)
                    assertEquals(JsonPrimitive(true), deleted["deleted"])
                }
                val draft = control.draftSkill(sessionId, "deepseek-official", "deepseek-v4-flash", "Draft fixture: $sessionId")
                assertEquals("draft-without-tools-$sessionId", draft)

            }
            val shell = shellEvidence.get()
            check(shell == ShellEvidence.Executed || shell == ShellEvidence.BackendUnavailable) {
                "The DSH shell produced an unexpected result: $shell"
            }
            instrumentation.sendStatus(2, Bundle().apply {
                putString("dshShell", shell.name)
                putString("androidProjectScript", "Executed")
            })
            if (args.getString("requireDshShell") == "true") {
                assertEquals("This device is a release gate for confined DSH shell execution.", ShellEvidence.Executed, shell)
            }
            if (migration) instrumentation.sendStatus(2, Bundle().apply {
                putString("migratedFromRuntimeVersion", source.version)
                putString("migratedFromPayloadSha256", source.payloadSha256)
                putString("migratedExistingSchedule", "true")
            })
        } catch (failure: Throwable) {
            val output = synchronized(stderr) { stderr.toString() }
            throw AssertionError("Harness host probe failed: ${failure.message}\n$output", failure)
        } finally {
            alarms.cancel(pending)
            context.unregisterReceiver(receiver)
            model.shutdown()
        }
    }

    @Test
    fun globalSkillIsRecoveredIfPublicationStopsBetweenRenames() = runBlocking {
        val library = HarnessSkillLibrary(context)
        val name = "recovery-probe-${sessionId.take(8)}"
        val root = HarnessSkillLibrary.hostHome(context)
        val installed = root.resolve("skills/$name")
        val previous = root.resolve(".deck-skill-previous-$name")
        val archive = File.createTempFile("harness-global-probe-", ".zip", context.cacheDir)
        val markdown = "---\nname: $name\ndescription: Global recovery probe.\n---\nOld contents.\n"
        try {
            ZipArchiveOutputStream(archive).use { zip ->
                zip.putArchiveEntry(ZipArchiveEntry("SKILL.md"))
                zip.write(markdown.toByteArray())
                zip.closeArchiveEntry()
            }
            library.prepareImport(null, Uri.fromFile(archive)).use { library.confirm(it) }
            assertTrue(name in library.list(null))
            assertFalse(name in library.list(key))
            assertTrue(installed.renameTo(previous))
            library.recoverForHost()
            assertEquals(markdown, library.installed(null, name).contents.markdown)
            assertFalse(previous.exists())
        } finally {
            installed.deleteRecursively()
            previous.deleteRecursively()
            archive.delete()
        }
    }

    @Test
    fun damagedUpdateLeavesInstalledRuntimeSelected() = runBlocking {
        val runtime = HarnessRuntime(context)
        val running = checkNotNull(runtime.active())
        val archive = File.createTempFile("corrupt-harness-update-", ".zip", context.cacheDir)
        try {
            ZipArchiveOutputStream(archive).use { zip ->
                mapOf("runtime.zip" to byteArrayOf(0, 1, 2), "runtime.sig" to ByteArray(384)).forEach { (name, bytes) ->
                    zip.putArchiveEntry(ZipArchiveEntry(name))
                    zip.write(bytes)
                    zip.closeArchiveEntry()
                }
            }
            assertTrue(runCatching { runtime.install(Uri.fromFile(archive)) }.isFailure)
            assertEquals(running, runtime.active())
            assertTrue(running.isDirectory)
        } finally {
            archive.delete()
        }
    }

    private fun session() = buildJsonObject { put("sessionId", sessionId) }
    private suspend fun waitSession(rpc: AcpClient) = rpc.request("session/wait", session(), timeoutMs = 90_000)

    private fun probeModel() = object : Dispatcher() {
        private val step = AtomicInteger()

        override fun dispatch(request: RecordedRequest): MockResponse {
            val body = request.body.readUtf8()
            return when (step.getAndIncrement()) {
                0 -> {
                    val date = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)
                        .format(Instant.now().plusSeconds(45))
                    tool("schedule_create", buildJsonObject {
                        put("title", "Android host probe")
                        put("prompt", "Load the host-probe project skill, then call the Android test tool.")
                        put("rrule", "DTSTART:$date\nRRULE:FREQ=DAILY;COUNT=1")
                        put("target", "this_session")
                    })
                }
                1 -> text("schedule-created")
                2 -> if ("host-probe" in body) tool("skill", buildJsonObject { put("name", "host-probe") })
                    else text("scheduled-prompt-missing")
                3 -> if (skillBody in body) tool("bash", buildJsonObject {
                    put("description", "Run the imported project skill script")
                    put("command", "sh .dsh/skills/host-probe/scripts/check")
                }) else text("project-skill-missing")
                4 -> {
                    val shell = when {
                        scriptResult in body -> ShellEvidence.Executed
                        "no sandbox backend is usable on this host; refusing to run the command unconfined" in body ->
                            ShellEvidence.BackendUnavailable
                        else -> {
                            runCatching { java.io.File(context.cacheDir, "unexpected-bash.txt").writeText(body) }
                            ShellEvidence.UnexpectedFailure
                        }
                    }
                    shellEvidence.set(shell)
                    tool("mcp__deck_phone__probe", buildJsonObject {})
                }
                5 -> if (toolResult in body) text(response) else text("phone-result-missing")
                6 -> {
                    val date = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)
                        .format(Instant.now().plusSeconds(3600))
                    tool("schedule_create", buildJsonObject {
                        put("title", "Android manual probe")
                        put("prompt", "Return the manual Android test marker.")
                        put("rrule", "DTSTART:$date\nRRULE:FREQ=DAILY;COUNT=1")
                        put("target", "this_session")
                    })
                }
                7 -> text("manual-schedule-created")
                8 -> if ("Return the manual Android test marker." in body) text(manualResult)
                    else text("manual-schedule-missing")
                9 -> {
                    val requestJson = Json.parseToJsonElement(body).jsonObject
                    val tools = requestJson["tools"] as? JsonArray
                    if ("Draft fixture: $sessionId" in body && tools.isNullOrEmpty()) text("draft-without-tools-$sessionId")
                    else text("draft-request-included-tools")
                }
                else -> text("unexpected-model-request")
            }
        }

        private fun text(value: String) = streamed(
            buildJsonObject { put("type", "text"); put("text", "") },
            buildJsonObject { put("type", "text_delta"); put("text", value) },
            "end_turn",
        )

        private fun tool(name: String, input: JsonObject) = streamed(
            buildJsonObject {
                put("type", "tool_use"); put("id", "toolu_${step.get()}"); put("name", name)
                putJsonObject("input") {}
            },
            buildJsonObject { put("type", "input_json_delta"); put("partial_json", input.toString()) },
            "tool_use",
        )

        private fun streamed(block: JsonObject, delta: JsonObject, reason: String): MockResponse {
            val frames = """
                {"type":"message_start","message":{"id":"msg_probe_${step.get()}","type":"message","role":"assistant","model":"deepseek-v4-flash","content":[],"stop_reason":null,"usage":{"input_tokens":100,"output_tokens":0}}}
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
}
