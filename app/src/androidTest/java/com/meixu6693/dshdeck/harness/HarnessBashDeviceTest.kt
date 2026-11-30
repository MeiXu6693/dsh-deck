package com.meixu6693.dshdeck.harness

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.meixu6693.dshdeck.cap.sandbox.AndroidSandbox
import com.meixu6693.dshdeck.cap.sandbox.SandboxDirs
import com.meixu6693.dshdeck.cap.sandbox.SandboxSmokeTest
import com.meixu6693.dshdeck.cap.sandbox.WorkspaceKey
import com.meixu6693.dshdeck.core.agent.ExternalTurn
import com.meixu6693.dshdeck.core.agent.TaskState
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus
import com.meixu6693.dshdeck.core.harness.AcpClient
import com.meixu6693.dshdeck.core.model.ToolSpec
import com.meixu6693.dshdeck.core.safety.gate.ConfirmationRequest
import com.meixu6693.dshdeck.core.tool.ToolExecution
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * True-session Android acceptance for the confined DSH bash tool. The model is
 * a local scripted service; every command really runs through DSH's sandbox
 * provider, the connector, Android's abwrap + libdeckrun runner, and the
 * persisted project session.
 */
@RunWith(AndroidJUnit4::class)
class HarnessBashDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val sessionId = UUID.randomUUID().toString()
    private val key = WorkspaceKey.Project("bash-probe-$sessionId")
    private val otherKey = WorkspaceKey.Project("bash-other-$sessionId")
    private val guide = "GUIDE-$sessionId"
    private val scriptMarker = "SCRIPT-$sessionId"
    private val synthetic = "synthetic-credential-$sessionId"
    private val events = Channel<JsonObject>(Channel.UNLIMITED)
    private val hostOutput = java.io.ByteArrayOutputStream()
    private val promptCalls = AtomicInteger()
    private val modelStep = AtomicInteger()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var model: MockWebServer? = null
    private var rpc: AcpClient? = null

    @After
    fun stopModel() {
        val client = rpc
        if (client != null) runBlocking {
            runCatching { client.request("shutdown", timeoutMs = 2_000) }
            runCatching { client.awaitDisconnect(2_000) }
            runCatching { client.close() }
        }
        model?.let { runCatching { it.shutdown() } }
        scope.cancel()
    }

    @Test
    fun workspaceWriteRunsProjectSkillAndBundledScript() = runBlocking {
        prepare()
        val host = launch("workspace-write")
        try {
            runA("skill")
            val text = toolResults()
            assertTrue(text, guide in text)
            assertTrue(text, scriptMarker in text)
            assertEquals("$scriptMarker\n", File(workspace(), "script-ran.txt").readText())
        } finally {
            host.close()
        }
    }

    @Test
    fun workspaceWriteIsIsolatedFromAnotherProjectAndCredentials() = runBlocking {
        prepare()
        val host = launch("workspace-write")
        try {
            runA("isolation")
            val text = toolResults()
            assertFalse("another project leaked: $text", synthetic in text)
            assertTrue(text, "ISOLATION-BLOCKED" in text)
            assertTrue(text, "LINK-BLOCKED" in text)
            assertFalse("credential environment leaked", "dsh-test-key" in text)
            assertFalse("anonymous environment leaked", "synthetic-env-$sessionId" in text)
            assertTrue("trusted DSH session facts are missing", "DSH_SESSION_ID=$sessionId" in text)
        } finally {
            host.close()
        }
    }

    @Test
    fun readOnlyRefusesWrites() = runBlocking {
        prepare()
        val host = launch("read-only")
        try {
            runA("readonly")
            val text = toolResults()
            assertTrue(text, "Read-only file system" in text)
            assertFalse(File(workspace(), "readonly-write.txt").exists())
        } finally {
            // Leave the shared harness profile writable for the other cases in this class.
            runCatching { checkNotNull(host.control).setDefaultSandboxMode("workspace-write") }
            host.close()
        }
    }

    @Test
    fun networkIsDenied() = runBlocking {
        prepare()
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 2_000
            val host = launch("workspace-write")
            try {
                runA("network", mapOf("PORT" to server.localPort.toString()))
                val text = toolResults()
                assertFalse("network unexpectedly opened: $text", "NET-OPEN" in text)
                assertTrue(text, "NET-BLOCKED" in text)
                assertFalse("toybox nc is required for this probe: $text", "NC-MISSING" in text)
                var connected = false
                try {
                    server.accept().close()
                    connected = true
                } catch (_: SocketTimeoutException) {
                }
                assertFalse("the confined command reached loopback", connected)
            } finally {
                host.close()
            }
        }
    }

    @Test
    fun timeoutCleansUpTheCommandTree() = runBlocking {
        prepare()
        val host = launch("workspace-write")
        try {
            runA("timeout")
            val text = toolResults()
            assertTrue(text, "timed out after 4000ms" in text)
            assertTrue("the timed-out command never started: $text", File(workspace(), "timeout-started.txt").exists())
            delay(6_000)
            assertFalse("a timed-out command kept a descendant", File(workspace(), "timeout-leak.txt").exists())
        } finally {
            host.close()
        }
    }

    @Test
    fun cancellationCleansUpTheCommandTree() = runBlocking {
        prepare()
        val host = launch("workspace-write")
        try {
            val live = checkNotNull(rpc)
            commandMode = "cancel"
            commandExtra = emptyMap()
            promptCalls.set(0)
            val prompt = async {
                runCatching {
                    live.request("session/prompt", promptBody("cancel"), timeoutMs = 120_000)
                    live.request("session/wait", session(), timeoutMs = 120_000)
                }
            }
            withTimeout(20_000) {
                while (true) {
                    val event = events.tryReceive().getOrNull()
                    if (event?.let {
                            it["event"]?.jsonObject?.get("type")?.jsonPrimitive?.contentOrNull == "tool/call" &&
                                it["event"]?.jsonObject?.get("data")?.jsonObject?.get("name")?.jsonPrimitive?.contentOrNull == "bash"
                        } == true) break
                    delay(100)
                }
            }
            val canceled = checkNotNull(host.control).cancelSession(sessionId)
            assertTrue("session/cancel was rejected", canceled)
            withTimeoutOrNull(20_000) { prompt.await() }
            // libdeckrun's supervisor spends up to ~12 s walking and SIGKILLing the
            // tree on cancellation; give it the whole budget before checking.
            delay(16_000)
            assertFalse("a cancelled command kept a descendant", File(workspace(), "cancel-leak.txt").exists())
        } finally {
            host.close()
        }
    }

    /**
     * One real OpenCode Go `deepseek-v4.1-flash` DSH session that must use the
     * confined bash tool on the project it was opened for. Gated by
     * `-e liveModel true` so the ordinary device gate stays deterministic.
     */
    @Test
    fun liveOpenCodeGoSessionRunsConfinedBash() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("Set -e liveModel true to run the live OpenCode Go session", args.getString("liveModel") == "true")
        check(context.packageName.endsWith(".harness")) { "Use the dedicated Harness test APK" }
        val access = HarnessAccess.open(context)
        assumeTrue(
            "OpenCode Go must be the configured provider for the live session",
            access.configuration.provider == HarnessProvider.OpenCodeGo,
        )
        val dirs = SandboxSmokeTest.prepareTestSandbox()
        val liveKey = WorkspaceKey.Project("bash-live-$sessionId")
        val other = dirs.workspace(WorkspaceKey.Project("bash-live-other-$sessionId")).apply { mkdirs() }
        val project = dirs.workspace(liveKey).apply { mkdirs() }
        val guide = "LIVE-GUIDE-$sessionId"
        val marker = "LIVE-WRITE-$sessionId"
        val secret = "LIVE-SECRET-$sessionId"
        File(project, ".dsh/skills/live-probe/references").mkdirs()
        File(project, ".dsh/skills/live-probe/SKILL.md").writeText(
            "---\nname: live-probe\ndescription: Read the live probe reference.\n---\n" +
                "Read references/guide.txt.\n",
        )
        File(project, ".dsh/skills/live-probe/references/guide.txt").writeText("$guide\n")
        File(other, "secret.txt").writeText("$secret\n")
        File(project, "live-escape").delete()
        android.system.Os.symlink(File(other, "secret.txt").path, File(project, "live-escape").path)
        val livePrompt = """
            Use the bash tool for four separate commands and nothing else. Run them in order from the
            project directory:
            1. cat .dsh/skills/live-probe/references/guide.txt
            2. printf '$marker' > live-write.txt && cat live-write.txt
            3. cat live-escape 2>/dev/null || printf 'LIVE-LINK-BLOCKED'
            4. env | grep -cE '^(OPENCODE_API_KEY|DEEPSEEK_API_KEY|DECK_SYNTHETIC)' || true
            Then reply with exactly four lines in this form and no other text:
            guide=<output of command 1>
            write=<output of command 2>
            link=<output of command 3>
            env=<output of command 4>
        """.trimIndent()
        val turn = object : ExternalTurn {
            override val prompt = livePrompt
            override val tools = emptyList<ToolSpec>()

            override fun preview(text: String) = Unit

            override suspend fun call(name: String, arguments: JsonObject): ToolExecution =
                ToolExecution(buildJsonObject { put("ok", false) })

            override suspend fun approve(request: ConfirmationRequest): Boolean = false
        }
        val state = withTimeout(300_000) {
            HarnessSdkSessionHost.get(context).run(
                access.sandbox,
                access.configuration,
                liveKey.wire,
                "/workspace/${project.name}",
                harnessSessionId("bash-live", liveKey),
                turn,
            )
        }
        val answer = (state as? TaskState.Succeeded)?.answer?.trim()
            ?: throw AssertionError("live session did not succeed: $state")
        try {
            assertTrue("project Skill relative path missing in: $answer", guide in answer)
            assertTrue("workspace write missing in: $answer", marker in answer)
            assertFalse("outside-project read leaked: $answer", secret in answer)
            assertTrue("outside-project read was not blocked: $answer", "LIVE-LINK-BLOCKED" in answer)
            assertTrue("credential environment leaked: $answer", "env=0" in answer)
            assertEquals(
                "the real session did not write through abwrap",
                "$marker",
                File(project, "live-write.txt").readText(),
            )
        } catch (failure: Throwable) {
            throw AssertionError("$failure\nlive answer:\n$answer", failure)
        }
    }

    private suspend fun prepare() {
        check(context.packageName.endsWith(".harness")) { "Use the dedicated Harness test APK" }
        val runtime = HarnessRuntime(context)
        if (!runtime.installed) {
            val bundle = File(context.cacheDir, "harness-probe-runtime.zip")
            check(bundle.isFile) { "Stage the signed runtime in cache/harness-probe-runtime.zip" }
            runtime.install(Uri.fromFile(bundle))
        }
        val expectedDigest = InstrumentationRegistry.getArguments().getString("expectedAbwrapDigest")
        if (expectedDigest != null) {
            val library = File(context.applicationInfo.nativeLibraryDir, "libabwrap.so")
            check(library.isFile) { "The packaged abwrap runner is missing" }
            val digest = MessageDigest.getInstance("SHA-256").digest(library.readBytes())
                .joinToString("") { "%02x".format(it) }
            assertEquals("The packaged abwrap runner digest changed", expectedDigest, digest)
            val expectedVersion = InstrumentationRegistry.getArguments().getString("expectedAbwrapVersion") ?: "3.0.4"
            val process = ProcessBuilder(library.path, "--version").redirectErrorStream(true).apply {
                environment().clear()
                environment()["PATH"] = "/system/bin"
            }.start()
            process.outputStream.close()
            val text = process.inputStream.bufferedReader().use { it.readText() }
            assertTrue("abwrap did not finish", process.waitFor(10, TimeUnit.SECONDS))
            assertEquals(0, process.exitValue())
            assertTrue(text, "abwrap $expectedVersion" in text)
        }
        val dirs = SandboxSmokeTest.prepareTestSandbox()
        val project = dirs.workspace(key).apply { mkdirs() }
        val other = dirs.workspace(otherKey).apply { mkdirs() }
        File(project, ".dsh/skills/bash-probe/references").mkdirs()
        File(project, ".dsh/skills/bash-probe/scripts").mkdirs()
        File(project, ".dsh/skills/bash-probe/SKILL.md").writeText(
            "---\nname: bash-probe\ndescription: Read the project guide and run the bundled script.\n---\n" +
                "Read $guide and run scripts/check.\n",
        )
        File(project, ".dsh/skills/bash-probe/references/guide.txt").writeText("$guide\n")
        File(project, ".dsh/skills/bash-probe/scripts/check").apply {
            writeText(
                // Android has no /bin/sh; PRoot resolves a script's shebang in the host root.
                "#!/system/bin/sh\nset -eu\ncd \"$(dirname \"$0\")/../../../..\"\n" +
                    "cat .dsh/skills/bash-probe/references/guide.txt\n" +
                    "printf '$scriptMarker\\n' > script-ran.txt\n" +
                    "printf '$scriptMarker\\n'\n",
            )
            setExecutable(true)
        }
        File(other, "secret.txt").writeText("$synthetic\n")
        File(project, "escape").delete()
        android.system.Os.symlink(File(other, "secret.txt").path, File(project, "escape").path)
        check(other.isDirectory)
    }

    private suspend fun launch(permission: String): HarnessHost.Process {
        val runtime = checkNotNull(HarnessRuntime(context).active())
        val dirs = SandboxSmokeTest.prepareTestSandbox()
        val sandbox = AndroidSandbox(dirs, { SandboxStatus.Ready(network = true) }, { emptyList() })
        model = MockWebServer().apply {
            dispatcher = modelDispatcher()
            start(InetAddress.getByName("127.0.0.1"), 0)
        }
        val env = mapOf(
            "DEEPSEEK_API_KEY" to "dsh-test-key",
            "DEEPSEEK_BASE_URL" to "http://127.0.0.1:${model!!.port}",
            "DSH_PERMISSION_MODE" to permission,
            "DECK_SYNTHETIC_CREDENTIAL" to "synthetic-env-$sessionId",
        )
        val process = HarnessHost(context, sandbox, runtime).open(
            key.wire, "", env, HarnessHost.Profile.Sdk, sharedWorkspaces = true,
        )
        val errors = StringBuilder()
        val errorFile = File(context.cacheDir, "bash-host-stderr.txt").apply { writeText("") }
        thread(isDaemon = true, name = "bash-test-stderr") {
            runCatching {
                process.stderr.bufferedReader().forEachLine {
                    errors.appendLine(it)
                    errorFile.appendText(it + "\n")
                }
            }
        }
        // Apply the requested sandbox mode before the ACP initialize: the policy write
        // restarts the SDK plugin, so doing it later would leave the session uninitialized.
        if (permission != "workspace-write") {
            val control = checkNotNull(process.control)
            var applied = false
            repeat(60) {
                if (!applied) {
                    applied = runCatching { control.setDefaultSandboxMode(permission) }.isSuccess
                    if (!applied) delay(250)
                }
            }
            if (!applied) throw AssertionError("could not apply sandbox mode $permission")
            delay(1_000)
        }
        val raw = hostOutput
        raw.reset()
        val observed = object : java.io.FilterInputStream(process.stdout) {
            override fun read(): Int = super.read().also { if (it >= 0) raw.write(it) }
            override fun read(b: ByteArray, off: Int, len: Int): Int =
                super.read(b, off, len).also { if (it > 0) raw.write(b, off, it) }
        }
        val client = AcpClient(scope, observed, process.stdin, {}, { JsonObject(emptyMap()) },
            notification = { method, params -> if (method == "session.event") events.trySend(params) })
        rpc = client
        try {
            client.request("initialize", buildJsonObject {
                put("cwd", "/workspace")
                put("provider", "deepseek-official")
                put("model", "deepseek-v4-flash")
            }, timeoutMs = 150_000)
            checkNotNull(process.control).ensureSession(sessionId, "/workspace/${dirs.workspace(key).name}")
            client.request("session/resume", session(), timeoutMs = 60_000)
        } catch (failure: Throwable) {
            throw AssertionError(
                "$failure\nhost stdout tail:\n${raw.toString(Charsets.UTF_8.name()).takeLast(4_000)}" +
                    "\nhost stderr:\n${errors.toString().takeLast(4_000)}",
                failure,
            )
        }
        return process
    }

    private suspend fun runA(mode: String, extra: Map<String, String> = emptyMap()) {
        val live = checkNotNull(rpc)
        promptCalls.set(0)
        commandMode = mode
        commandExtra = extra
        try {
            live.request("session/prompt", promptBody(mode), timeoutMs = 120_000)
            live.request("session/wait", session(), timeoutMs = 120_000)
        } catch (failure: Throwable) {
            throw AssertionError(
                "runA($mode) failed: $failure\nhost stdout tail:\n" +
                    hostOutput.toString(Charsets.UTF_8.name()).takeLast(4_000) +
                    "\nhost stderr:\n" +
                    runCatching { File(context.cacheDir, "bash-host-stderr.txt").readText() }.getOrDefault(""),
                failure,
            )
        }
        delay(200)
    }

    private fun promptBody(mode: String) = buildJsonObject {
        put("sessionId", sessionId)
        putJsonArray("contentBlocks") {
            add(buildJsonObject { put("type", "text"); put("text", "RUN:$mode") })
        }
    }

    private fun session() = buildJsonObject { put("sessionId", sessionId) }

    private fun toolResults(): String {
        val result = StringBuilder()
        while (true) {
            val event = events.tryReceive().getOrNull() ?: break
            if (event["sessionId"]?.jsonPrimitive?.contentOrNull != sessionId) continue
            if (event["event"]?.jsonObject?.get("type")?.jsonPrimitive?.contentOrNull == "tool/result") {
                result.append(event.toString()).append('\n')
            }
        }
        return result.toString()
    }

    private fun workspace(): File = SandboxSmokeTest.prepareTestSandbox().workspace(key)

    /** Real on-disk directory name (``p-<id>``), not the wire form (``p:<id>``). */
    private fun wirePath(key: WorkspaceKey): String =
        "/workspace/" + SandboxSmokeTest.prepareTestSandbox().workspace(key).name

    @Volatile private var commandMode: String = ""
    @Volatile private var commandExtra: Map<String, String> = emptyMap()

    private fun command(): String = when (commandMode) {
        // abwrap does not grant execute on the workspace (only read/write), so a
        // project script runs through the shell instead of execve.
        "skill" -> "sh .dsh/skills/bash-probe/scripts/check"
        "isolation" ->
            "cat ${wirePath(otherKey)}/secret.txt 2>/dev/null && printf 'ISOLATION-LEAK\\n' || printf 'ISOLATION-BLOCKED\\n';" +
                "cat escape 2>/dev/null && printf 'LINK-LEAK\\n' || printf 'LINK-BLOCKED\\n'; env"
        "readonly" -> "set -e; printf x > readonly-write.txt; printf 'WROTE\\n'"
        "timeout" -> "printf started > timeout-started.txt; sleep 12; printf leaked > timeout-leak.txt; sleep 30"
        "cancel" -> "sleep 3; printf leaked > cancel-leak.txt; sleep 30"
        "network" -> "/system/bin/toybox nc --help >/dev/null 2>&1 || { printf 'NC-MISSING\\n'; exit 0; }; " +
            "printf '' | /system/bin/toybox nc -w 1 127.0.0.1 ${commandExtra["PORT"]} >/dev/null 2>&1 && printf 'NET-OPEN\\n' || printf 'NET-BLOCKED\\n'"
        else -> "printf 'UNKNOWN\\n'"
    }

    private fun bashInput(): JsonObject = buildJsonObject {
        put("command", command())
        put("description", "Run the confined Bash acceptance probe")
        if (commandMode == "timeout") put("timeoutMs", 4000)
    }

    private fun modelDispatcher() = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            request.body.readUtf8()
            val call = promptCalls.getAndIncrement()
            return when {
                commandMode == "skill" && call == 0 -> tool("skill", buildJsonObject { put("name", "bash-probe") })
                commandMode == "skill" && call == 1 -> tool("bash", bashInput())
                commandMode != "skill" && call == 0 -> tool("bash", bashInput())
                else -> text("done-$commandMode")
            }
        }

        private fun text(value: String) = streamed(
            buildJsonObject { put("type", "text"); put("text", "") },
            buildJsonObject { put("type", "text_delta"); put("text", value) },
            "end_turn",
        )

        private fun tool(name: String, input: JsonObject) = streamed(
            buildJsonObject {
                put("type", "tool_use"); put("id", "toolu_${modelStep.getAndIncrement()}"); put("name", name)
                putJsonObject("input") {}
            },
            buildJsonObject { put("type", "input_json_delta"); put("partial_json", input.toString()) },
            "tool_use",
        )

        private fun streamed(block: JsonObject, delta: JsonObject, reason: String): MockResponse {
            val frames = """
                {"type":"message_start","message":{"id":"msg_probe_${modelStep.getAndIncrement()}","type":"message","role":"assistant","model":"deepseek-v4-flash","content":[],"stop_reason":null,"usage":{"input_tokens":100,"output_tokens":0}}}
                {"type":"content_block_start","index":0,"content_block":$block}
                {"type":"content_block_delta","index":0,"delta":$delta}
                {"type":"content_block_stop","index":0}
                {"type":"message_delta","delta":{"stop_reason":"$reason","stop_sequence":null},"usage":{"output_tokens":10}}
                {"type":"message_stop"}
            """.trimIndent().lines()
            val response = frames.joinToString(separator = "") {
                "event: ${Json.parseToJsonElement(it).jsonObject["type"]!!.jsonPrimitive.content}\ndata: $it\n\n"
            }
            return MockResponse().setHeader("Content-Type", "text/event-stream").setBody(response)
        }
    }
}
