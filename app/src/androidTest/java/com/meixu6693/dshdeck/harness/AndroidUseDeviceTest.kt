package com.meixu6693.dshdeck.harness

import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.meixu6693.dshdeck.cap.sandbox.SandboxDirs
import com.meixu6693.dshdeck.cap.sandbox.WorkspaceKey
import com.meixu6693.dshdeck.core.harness.AndroidUseBounds
import com.meixu6693.dshdeck.core.harness.AndroidUseMetadata
import com.meixu6693.dshdeck.core.agent.ExternalTurn
import com.meixu6693.dshdeck.core.tool.ToolExecution
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import com.meixu6693.dshdeck.core.harness.PhoneCallAdmission
import com.meixu6693.dshdeck.core.harness.PhoneCapabilities
import com.meixu6693.dshdeck.task.WebPhoneTurns
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidUseDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val target = instrumentation.targetContext

    private fun isIsolatedTarget(): Boolean =
        target.packageName.endsWith(".dev.cua") || target.packageName.endsWith(".dev.v3")

    @Test
    fun onlyTheIsolatedCuaPackagesAreExercised() {
        assumeTrue(isIsolatedTarget())
        assertEquals(target.packageName + ".test", instrumentation.context.packageName)
    }

    @Test
    fun capabilitiesAdvertiseAndroidUseV3AndAllInputTools() {
        assumeTrue(isIsolatedTarget())
        val tools = listOf(
            "phone_list_apps", "phone_launch_app", "phone_list_elements", "phone_screenshot",
            "phone_tap", "phone_scroll", "phone_type_text", "phone_clear_text", "phone_back",
        )
        val payload = PhoneCapabilities.payload(tools)
        assertEquals(1, payload["schemaVersion"]!!.jsonPrimitive.int)
        assertEquals(3, payload["androidUseVersion"]!!.jsonPrimitive.int)
        val offered = payload["tools"]!!.let { it as kotlinx.serialization.json.JsonArray }
            .map { it.jsonPrimitive.content }.toSet()
        assertTrue(offered.containsAll(tools))
    }

    @Test
    fun androidUseMetadataRejectsStaleAndWrongDisplay() {
        val meta = AndroidUseMetadata(
            "com.example.probe", 0, 3, 9, "display:3:window:1", 1080, 2400,
            AndroidUseBounds(0, 0, 1080, 2400), "display:3:gen:9",
        )
        assertTrue(meta.sameTarget(AndroidUseMetadata.parseRequest(meta.toJson())!!, requireWindow = true))
        assertFalse(meta.sameTarget(meta.copy(generation = 8), requireWindow = true))
        assertFalse(meta.sameTarget(meta.copy(displayId = 0), requireWindow = true))
        val admission = PhoneCallAdmission("task", { true }, meta)
        assertEquals(meta, admission.expectedAndroidUse)
    }

    @Test
    fun controlledProbePageMarksAfterButtonClick() {
        assumeTrue(isIsolatedTarget())
        val context = instrumentation.context
        val automation = instrumentation.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val component = context.packageName + "/" + HarnessScreenProbeActivity::class.java.name
        val started = automation.executeShellCommand("am start -W -n $component")
            .let { java.io.FileInputStream(it.fileDescriptor).bufferedReader().use { reader -> reader.readText() } }
        assertTrue("probe page did not start: $started", "Status: ok" in started || "Complete" in started)
        try {
            val ready = awaitNode(automation) { node ->
                node.isVisibleToUser && node.text?.toString() == "Harness probe ready"
            }
            assertNotNull("probe page did not render", ready)
            val button = awaitNode(automation) { node ->
                node.isVisibleToUser && node.text?.toString()?.equals("Mark probe", ignoreCase = true) == true
            }
            assertNotNull("Mark probe button missing", button)
            val clicked = button!!.performAction(AccessibilityNodeInfo.ACTION_CLICK) ||
                button.parent?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            assertTrue("Mark probe button was not clickable", clicked)
            val marked = awaitNode(automation) { node ->
                node.isVisibleToUser && node.text?.toString() == "Harness probe marked"
            }
            assertNotNull("probe page did not update after Mark probe", marked)
        } finally {
            runCatching { automation.executeShellCommand("am force-stop ${context.packageName}")?.close() }
        }
    }


    @Test
    fun isolatedEndpointForHostModelE2E() = runBlocking {
        assumeTrue(isIsolatedTarget())
        assumeTrue(InstrumentationRegistry.getArguments().getString("androidUseE2e") == "1")
        val context = target.applicationContext
        val testPackage = "com.meixu6693.androiduse.probe"
        check(instrumentation.context.packageName == target.packageName + ".test")
        val dirs = SandboxDirs(context)
        val key = WorkspaceKey.Conversation("android-use-" + java.util.UUID.randomUUID())
        dirs.workspace(key).mkdirs()
        val delegate = WebPhoneTurns.producer(context)
        val state = File(context.filesDir, "android-use-state")
        val choice = File(context.filesDir, "android-use-review")
        val done = File(context.filesDir, "android-use-e2e-done")
        listOf(choice, state, done).forEach { it.delete() }
        var launched = false
        var tapped = false
        var observed = false
        fun JsonObject.scalar(k: String) = (this[k] as? JsonPrimitive)?.content
        fun reject() = ToolExecution(buildJsonObject { put("ok", false); put("error", "outside_probe") })
        // Narrow the *real* Web turn before exposing it to a model. No fallback UI driver.
        val restricted = WebSessionRegistry.SessionProducer { host, session, place ->
            val actual = delegate.open(host, session, place) ?: return@SessionProducer null
            val turn = object : ExternalTurn by actual.turn {
                override suspend fun call(name: String, arguments: JsonObject): ToolExecution {
                    when (name) {
                        "phone_list_apps" -> {
                            val rows = actual.turn.call(name, arguments).content["apps"] as? JsonArray ?: return reject()
                            val only = rows.filterIsInstance<JsonObject>().filter {
                                it.scalar("package") == testPackage && "user" !in it
                            }
                            return ToolExecution(buildJsonObject {
                                put("ok", true); put("apps", JsonArray(only))
                            })
                        }
                        "phone_launch_app" -> if (arguments.scalar("package") != testPackage ||
                            arguments.keys != setOf("package") || launched) return reject()
                        "phone_observe" -> if (!launched || arguments.isNotEmpty()) return reject()
                        "phone_list_elements" -> if (!launched || arguments.isNotEmpty()) return reject()
                        "phone_tap" -> {
                            val ref = arguments.scalar("ref")
                            if (!launched || tapped || ref == null || !ref.matches(Regex("@e\\d+")) ||
                                arguments.scalar("snapshotId").isNullOrBlank() || arguments.scalar("clicks") != "1" ||
                                arguments.keys != setOf("ref", "snapshotId", "clicks")) return reject()
                            tapped = true
                        }
                        else -> return reject()
                    }
                    val callResult = actual.turn.call(name, arguments)
                    val result = callResult.content
                    if (result["ok"] != JsonPrimitive(true)) return ToolExecution(buildJsonObject {
                        put("ok", false); put("error", result.scalar("error") ?: "probe_failed")
                    })
                    val meta = result["_androidUse"] as? JsonObject
                    if (name == "phone_launch_app") launched = true
                    if (name == "phone_list_elements") {
                        if (meta?.scalar("package") != testPackage || (meta.scalar("displayId")?.toIntOrNull() ?: 0) <= 0 ||
                            result.scalar("currentApp") != testPackage) return reject()
                        val items = (result["elements"] as? JsonArray)?.filterIsInstance<JsonObject>() ?: return reject()
                        val allowed = items.filter {
                            it.scalar("name")?.lowercase() in setOf("mark probe", "harness probe ready", "harness probe marked")
                        }
                        val button = allowed.singleOrNull { it.scalar("name").equals("Mark probe", true) }
                        if (tapped && allowed.any { it.scalar("name") == "Harness probe marked" }) observed = true
                        return ToolExecution(JsonObject(result.filterKeys {
                            it in setOf("ok", "_androidUse", "snapshotId", "currentApp", "viewport", "protected",
                                "screenChangedDuringRead", "readable")
                        } + ("elements" to JsonArray(allowed))))
                    }
                    if (name == "phone_observe") {
                        return ToolExecution(JsonObject(result.filterKeys {
                            it in setOf("ok", "_androidUse", "currentApp", "snapshotPreserved", "width", "height")
                        }), images = callResult.images)
                    }
                    return ToolExecution(JsonObject(result.filterKeys { it in setOf("ok", "dispatched", "_androidUse") }))
                }
            }
            WebSessionRegistry.Produced(turn) { actual.release() }
        }
        val endpoint = WebPhoneBridge.open(key, "/workspace", restricted, PhoneControlSettings.get(context))
        val info = File(context.filesDir, "android-use-e2e.json")
        info.writeText(buildJsonObject {
            put("url", endpoint.phoneUrl)
            put("authorization", endpoint.phoneAuthorization)
            put("hostId", endpoint.hostId)
            put("workspace", key.wire)
            put("testPackage", instrumentation.context.packageName)
        }.toString())
        try {
            val deadline = SystemClock.uptimeMillis() + 360_000L
            while (!done.exists() && SystemClock.uptimeMillis() < deadline) {
                val ask = PhoneApprovalPrompt.current.value
                if (ask != null && ask.detail.contains(testPackage)) {
                    state.writeText("probe-approval")
                    if (choice.isFile && choice.readText().trim() == "once" && choice.delete() &&
                        PhoneApprovalPrompt.current.value === ask) {
                        PhoneApprovalPrompt.answer(PhoneApprovalPrompt.Decision.Once)
                        state.delete()
                    }
                } else if (observed) state.writeText("verified")
                delay(180)
            }
            assertTrue("real secondary display did not report Harness probe marked", observed && done.exists())
        } finally {
            endpoint.close()
            state.delete()
            choice.delete()
            info.delete()
            done.delete()
            runCatching { runBlocking { dirs.deleteWorkspace(key) } }
        }
    }

    private fun awaitNode(
        automation: android.app.UiAutomation,
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? {
        val deadline = SystemClock.uptimeMillis() + 10_000L
        do {
            val root = automation.rootInActiveWindow
            if (root != null) find(root, predicate, 0)?.let { return it }
            SystemClock.sleep(100)
        } while (SystemClock.uptimeMillis() < deadline)
        return null
    }

    private fun find(
        node: AccessibilityNodeInfo?,
        predicate: (AccessibilityNodeInfo) -> Boolean,
        depth: Int,
    ): AccessibilityNodeInfo? {
        if (node == null || depth > 40) return null
        if (predicate(node)) return node
        for (i in 0 until node.childCount) {
            find(node.getChild(i), predicate, depth + 1)?.let { return it }
        }
        return null
    }
}
