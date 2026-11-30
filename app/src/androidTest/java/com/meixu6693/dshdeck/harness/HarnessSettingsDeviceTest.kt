package com.meixu6693.dshdeck.harness

import android.content.Context
import android.net.LocalSocket
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.meixu6693.dshdeck.core.agent.ExternalTurn
import com.meixu6693.dshdeck.core.model.ToolSpec
import com.meixu6693.dshdeck.core.safety.gate.ConfirmationRequest
import com.meixu6693.dshdeck.core.safety.gate.IrrevAction
import com.meixu6693.dshdeck.core.tool.ToolExecution
import com.meixu6693.dshdeck.settings.FeatureFlags
import com.meixu6693.dshdeck.settings.ThemeMode
import java.io.File
import java.util.UUID
import kotlin.concurrent.thread
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Focused contract tests for the standalone Harness setting catalog and its MCP surface.
 *
 * These tests never configure a provider or write a key. The only secret-ish setting touched
 * (`model.accounts`) is read for its `configured` boolean; no value is returned by design.
 */
@RunWith(AndroidJUnit4::class)
class HarnessSettingsDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun standaloneBuildOnly() {
        assumeTrue("Requires the standalone Harness product", context.packageName.endsWith(".harness"))
    }

    @Test
    fun catalogKeepsStableIdsAndBindingContracts() {
        val entries = HarnessSettingCatalog.entries
        assertEquals("setting ids are unique", entries.size, entries.map { it.id }.distinct().size)
        val required = setOf(
            "model.current", "model.accounts", "model.test", "workspace.files",
            "updates.channel", "preferences.resident", "tools.plugins", "phone.accessibility",
        )
        assertTrue("catalog is missing an expected entry: $required", required.all { id -> entries.any { it.id == id } })

        val files = entries.single { it.id == "workspace.files" }
        assertEquals(SettingGroup.Workspace, files.group)
        val sandbox = files.binding as SettingBinding.Sandbox
        assertTrue("the option set comes from the host, not a static list", files.choices.isEmpty())
        assertEquals(SettingEffect.NextSession, sandbox.effect)

        val channel = entries.single { it.id == "updates.channel" }
        val channelBinding = channel.binding as SettingBinding.Preference
        assertFalse("update channel is a normal row", channel.advanced)
        assertEquals(HarnessChannel.entries.map { it.tag }, channelBinding.choices)
        assertEquals(SettingEffect.Immediate, channelBinding.effect)

        assertTrue((entries.single { it.id == "model.accounts" }.binding as SettingBinding.Native).sensitive)
        assertTrue((entries.single { it.id == "tools.plugins" }.binding as SettingBinding.Native).sensitive)
        assertEquals(
            NativeSetting.TestModel,
            (entries.single { it.id == "model.test" }.binding as SettingBinding.Native).destination,
        )
        assertEquals(listOf("false", "true"), entries.single { it.id == "preferences.resident" }.choices)
        assertEquals(
            NativeSetting.Bash,
            (entries.single { it.id == "tools.bash" }.binding as SettingBinding.Native).destination,
        )

        assertTrue("alias search must match Chinese text", files.matches(context, "文件权限"))
        assertTrue("alias search must match release-channel text", channel.matches(context, "alpha"))
        assertTrue(
            "alias search must match model text",
            entries.single { it.id == "model.current" }.matches(context, "主模型"),
        )
    }

    @Test
    fun searchDiscoversAllSettingsAndAdvancedFlag() = runBlocking {
        val mcp = HarnessSettingsMcp(context, { error("search does not need a host connection") })

        val all = call(mcp, "search_settings", buildJsonObject { put("query", "") })
        assertEquals(true, all["ok"]!!.jsonPrimitive.boolean)
        assertEquals(
            HarnessSettingCatalog.entries.map { it.id },
            all["settings"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content },
        )

        val found = call(mcp, "search_settings", buildJsonObject { put("query", "alpha") })
        val channel = found["settings"]!!.jsonArray
            .map { it.jsonObject }
            .single { it["id"]!!.jsonPrimitive.content == "updates.channel" }
        assertEquals(false, channel["advanced"]!!.jsonPrimitive.boolean)
        assertEquals("immediate", channel["applies"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("get", "set_with_confirmation"),
            channel["operations"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals(
            HarnessChannel.entries.map { it.tag },
            channel["choices"]!!.jsonArray.map { it.jsonPrimitive.content },
        )

        val words = call(mcp, "search_settings", buildJsonObject { put("query", "update channel") })
        val wordsIds = words["settings"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content }
        assertTrue(wordsIds.contains("updates.channel"))

        val tooLong = call(mcp, "search_settings", buildJsonObject { put("query", "x".repeat(201)) })
        assertEquals("invalid_arguments", tooLong["error"]!!.jsonPrimitive.content)
        val extra = call(mcp, "search_settings", buildJsonObject {
            put("query", "channel")
            put("unexpected", true)
        })
        assertEquals("invalid_arguments", extra["error"]!!.jsonPrimitive.content)
    }

    @Test
    fun sensitiveReadsExposeConfigurationOnly() = runBlocking {
        val mcp = HarnessSettingsMcp(context, { error("read does not need a host connection") })

        val plugins = call(mcp, "get_setting", buildJsonObject { put("id", "tools.plugins") })
        assertEquals(true, plugins["ok"]!!.jsonPrimitive.boolean)
        assertTrue("plugin readiness must be a live boolean", plugins["configured"] is JsonPrimitive)
        assertFalse(plugins.containsKey("value"))
        assertFalse(plugins.containsKey("effective_value"))
        assertFalse(plugins.containsKey("state"))

        val credentials = call(mcp, "get_setting", buildJsonObject { put("id", "model.accounts") })
        assertEquals(true, credentials["ok"]!!.jsonPrimitive.boolean)
        assertTrue("configured must be reported as a boolean", credentials["configured"] is JsonPrimitive)
        assertFalse("API key material must never be returned", credentials.containsKey("value"))
        assertFalse(credentials.containsKey("effective_value"))
        assertFalse(credentials.containsKey("state"))
    }

    @Test
    fun denyLeavesTheModeUnchangedAndSkipsTheWrite() = runBlocking {
        FakeSandboxHost(context, "read-only").use { host ->
            val mcp = HarnessSettingsMcp(context, { host.control() })
            val requests = mutableListOf<ConfirmationRequest>()
            val result = call(
                mcp, "set_setting",
                buildJsonObject {
                    put("id", "workspace.files")
                    put("value", "workspace-write")
                },
                turn(approve = false, requests = requests),
            )

            assertEquals(false, result["ok"]!!.jsonPrimitive.boolean)
            assertEquals("declined", result["error"]!!.jsonPrimitive.content)
            assertEquals(1, requests.size)
            val request = requests.single()
            assertEquals(IrrevAction.other, request.action)
            assertEquals(context.getString(HarnessSettingCatalog.entries.single { it.id == "workspace.files" }.title), request.target)
            assertEquals("Deck", request.app)
            assertTrue(request.content.contains("read-only"))
            assertTrue(request.content.contains("workspace-write"))
            assertTrue("a declined change must not write", host.writes().isEmpty())
            assertEquals("read-only", host.mode())
        }
    }

    @Test
    fun approvalWritesTheModeBack() = runBlocking {
        FakeSandboxHost(context, "read-only").use { host ->
            val mcp = HarnessSettingsMcp(context, { host.control() })
            val requests = mutableListOf<ConfirmationRequest>()
            val result = call(
                mcp, "set_setting",
                buildJsonObject {
                    put("id", "workspace.files")
                    put("value", "workspace-write")
                },
                turn(approve = true, requests = requests),
            )

            assertEquals(true, result["ok"]!!.jsonPrimitive.boolean)
            assertEquals("workspace-write", result["value"]!!.jsonPrimitive.content)
            assertEquals("workspace-write", result["effective_value"]!!.jsonPrimitive.content)
            assertEquals("effective", result["state"]!!.jsonPrimitive.content)
            assertEquals(1, requests.size)
            assertEquals(listOf("workspace-write"), host.writes())
            assertEquals("workspace-write", host.mode())
        }
    }

    @Test
    fun sameValueDoesNotAskForConfirmation() = runBlocking {
        FakeSandboxHost(context, "workspace-write").use { host ->
            val mcp = HarnessSettingsMcp(context, { host.control() })
            val requests = mutableListOf<ConfirmationRequest>()
            val result = call(
                mcp, "set_setting",
                buildJsonObject {
                    put("id", "workspace.files")
                    put("value", "workspace-write")
                },
                turn(approve = true, requests = requests),
            )

            assertEquals(true, result["ok"]!!.jsonPrimitive.boolean)
            assertEquals(0, requests.size)
            assertTrue(host.writes().isEmpty())
        }
    }

    @Test
    fun unavailableModeIsRejectedBeforeConfirmation() = runBlocking {
        FakeSandboxHost(context, "read-only").use { host ->
            val mcp = HarnessSettingsMcp(context, { host.control() })
            val requests = mutableListOf<ConfirmationRequest>()
            val result = call(
                mcp, "set_setting",
                buildJsonObject {
                    put("id", "workspace.files")
                    put("value", "danger-full-access")
                },
                turn(approve = true, requests = requests),
            )

            assertEquals("mode_not_allowed", result["error"]!!.jsonPrimitive.content)
            assertEquals(0, requests.size)
            assertTrue(host.writes().isEmpty())
            assertEquals("read-only", host.mode())
        }
    }

    @Test
    fun confirmationTimeoutWritesNothing() = runBlocking {
        FakeSandboxHost(context, "read-only").use { host ->
            val mcp = HarnessSettingsMcp(context, { host.control() })
            val slow = object : ExternalTurn {
                override val prompt = ""
                override val tools = emptyList<ToolSpec>()
                override fun preview(text: String) = Unit
                override suspend fun call(name: String, arguments: JsonObject): ToolExecution =
                    ToolExecution(buildJsonObject { put("ok", false) })
                override suspend fun approve(request: ConfirmationRequest): Boolean {
                    delay(46_000)
                    return true
                }
            }
            val result = withTimeout(60_000) {
                mcp.call("set_setting", buildJsonObject {
                    put("id", "workspace.files")
                    put("value", "workspace-write")
                }) { slow }.content
            }
            assertEquals("confirmation_timeout", result["error"]!!.jsonPrimitive.content)
            assertTrue("a timed-out confirmation must not write", host.writes().isEmpty())
            assertEquals("read-only", host.mode())
        }
    }

    @Test
    fun cancelledConfirmationWritesNothing() = runBlocking {
        FakeSandboxHost(context, "read-only").use { host ->
            val mcp = HarnessSettingsMcp(context, { host.control() })
            val call = async {
                mcp.call("set_setting", buildJsonObject {
                    put("id", "workspace.files")
                    put("value", "workspace-write")
                }) { turn(approve = false) }
            }
            delay(300)
            call.cancelAndJoin()
            delay(200)
            assertTrue("a cancelled confirmation must not write", host.writes().isEmpty())
            assertEquals("read-only", host.mode())
        }
    }

    @Test
    fun concurrentLocalPreferenceChangeRequiresFreshConfirmation() = runBlocking {
        val flags = FeatureFlags.get(context)
        val original = flags.themeMode()
        try {
            flags.setThemeMode(ThemeMode.System)
            val mcp = HarnessSettingsMcp(context, { error("preference changes do not need a host connection") })
            val requests = mutableListOf<ConfirmationRequest>()
            val result = call(
                mcp, "set_setting",
                buildJsonObject {
                    put("id", "preferences.appearance")
                    put("value", "Light")
                },
                turn(approve = true, requests = requests) { count ->
                    // Simulate another writer between the read and the first write.
                    if (count == 1) flags.setThemeMode(ThemeMode.Dark)
                },
            )

            assertEquals(true, result["ok"]!!.jsonPrimitive.boolean)
            assertEquals("Light", result["value"]!!.jsonPrimitive.content)
            assertEquals("two confirmations after the stale preference", 2, requests.size)
            assertTrue("the first prompt shows the value observed before the concurrent write", requests.first().content.contains("System"))
            assertTrue("the second prompt shows the value re-read after the conflict", requests.last().content.contains("Dark"))
            assertEquals(ThemeMode.Light, flags.themeMode())
        } finally {
            flags.setThemeMode(original)
        }
    }

    @Test
    fun invalidAndNativeChangesFailClosed() = runBlocking {
        FakeSandboxHost(context, "read-only").use { host ->
            val mcp = HarnessSettingsMcp(context, { host.control() })

            assertEquals(
                "mode_not_allowed",
                call(mcp, "set_setting", buildJsonObject {
                    put("id", "workspace.files")
                    put("value", "root")
                })["error"]!!.jsonPrimitive.content,
            )
            assertEquals(
                "native_entry_required",
                call(mcp, "set_setting", buildJsonObject {
                    put("id", "tools.plugins")
                    put("value", "anything")
                })["error"]!!.jsonPrimitive.content,
            )
            assertEquals(
                "conversation_unavailable",
                call(mcp, "set_setting", buildJsonObject {
                    put("id", "workspace.files")
                    put("value", "workspace-write")
                })["error"]!!.jsonPrimitive.content,
            )
            assertEquals(
                "invalid_arguments",
                call(mcp, "set_setting", buildJsonObject { put("id", "workspace.files") })["error"]!!.jsonPrimitive.content,
            )
            assertEquals(
                "unknown_setting",
                call(mcp, "get_setting", buildJsonObject { put("id", "missing.setting") })["error"]!!.jsonPrimitive.content,
            )
            assertEquals(
                "invalid_arguments",
                call(mcp, "get_setting", buildJsonObject {
                    put("id", "workspace.files")
                    put("extra", true)
                })["error"]!!.jsonPrimitive.content,
            )
            assertEquals(
                "unknown_tool",
                call(mcp, "unknown_tool", buildJsonObject {})["error"]!!.jsonPrimitive.content,
            )
            assertTrue("failed changes must not write", host.writes().isEmpty())
        }
    }

    private suspend fun call(
        mcp: HarnessSettingsMcp,
        name: String,
        args: JsonObject,
        turn: ExternalTurn? = null,
    ): JsonObject = withTimeout(10_000) {
        mcp.call(name, args) { turn }.content
    }

    private fun turn(
        approve: Boolean,
        requests: MutableList<ConfirmationRequest> = mutableListOf(),
        afterApprove: (Int) -> Unit = {},
    ): ExternalTurn = object : ExternalTurn {
        override val prompt = ""
        override val tools = emptyList<ToolSpec>()

        override fun preview(text: String) = Unit

        override suspend fun call(name: String, arguments: JsonObject): ToolExecution =
            ToolExecution(buildJsonObject { put("ok", false) })

        override suspend fun approve(request: ConfirmationRequest): Boolean {
            requests += request
            afterApprove(requests.size)
            return approve
        }
    }
}

/**
 * Minimal sandbox-policy host for [HarnessHostControl]. It answers the two
 * `settings/default-sandbox-mode` shapes the permission setting uses.
 */
private class FakeSandboxHost(context: Context, initialMode: String) : AutoCloseable {
    private val path = File(context.cacheDir, "sandbox-${UUID.randomUUID().toString().take(8)}.sock")
    private val server = HarnessLocalServer(path)
    private val lock = Any()
    private var mode = initialMode
    private val writes = mutableListOf<String>()
    private val acceptor = thread(name = "fake-sandbox-host", isDaemon = true) {
        while (true) {
            val socket = runCatching { server.accept() }.getOrNull() ?: break
            thread(name = "fake-sandbox-request", isDaemon = true) { socket.use(::handle) }
        }
    }

    fun control() = HarnessHostControl(path)

    fun mode(): String = synchronized(lock) { mode }

    fun writes(): List<String> = synchronized(lock) { writes.toList() }

    private fun handle(socket: LocalSocket) {
        val line = socket.inputStream.bufferedReader().readLine() ?: return
        val request = Json.parseToJsonElement(line).jsonObject
        val result: JsonElement = when (request["operation"]?.jsonPrimitive?.contentOrNull) {
            "settings/default-sandbox-mode" -> sandbox(request)
            else -> JsonPrimitive(false)
        }
        val response = buildJsonObject { put("result", result) }.toString() + "\n"
        socket.outputStream.write(response.encodeToByteArray())
        socket.outputStream.flush()
    }

    private fun sandbox(request: JsonObject): JsonObject {
        val requested = request["mode"]?.jsonPrimitive?.contentOrNull
        if (requested == null) {
            return buildJsonObject {
                put("mode", mode())
                put("defaultMode", mode())
                put("modes", modes())
                put("modesSource", "dsh")
            }
        }
        val saved = synchronized(lock) {
            if (requested == "read-only" || requested == "workspace-write") {
                writes += requested
                mode = requested
                true
            } else {
                false
            }
        }
        return buildJsonObject {
            put("mode", mode())
            put("requested", requested)
            put("saved", saved)
            put("defaultMode", mode())
            put("modes", modes())
            put("modesSource", "dsh")
        }
    }

    private fun modes() = buildJsonArray {
        add(buildJsonObject { put("id", "read-only"); put("available", true) })
        add(buildJsonObject { put("id", "workspace-write"); put("available", true) })
        add(buildJsonObject {
            put("id", "danger-full-access")
            put("available", false)
            put("reason", "no_unconfined_channel")
        })
    }

    override fun close() {
        runCatching { server.close() }
        runCatching { acceptor.join(2_000) }
        path.delete()
    }
}
