package com.meixu6693.dshdeck.core.action

import com.meixu6693.dshdeck.core.assembly.toolDispatcher
import com.meixu6693.dshdeck.core.harness.PhoneCallAdmission
import com.meixu6693.dshdeck.core.harness.PhoneLaunchRecovery
import com.meixu6693.dshdeck.core.safety.guard.OperationGuards
import com.meixu6693.dshdeck.core.model.Part
import com.meixu6693.dshdeck.core.run.ManualControl
import com.meixu6693.dshdeck.core.tool.FakeScreen
import com.meixu6693.dshdeck.core.tool.execute
import com.meixu6693.dshdeck.core.screen.uistate.ActionResult
import com.meixu6693.dshdeck.core.screen.uistate.ScreenPort
import com.meixu6693.dshdeck.core.screen.uistate.ScreenSnapshot
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualControlExecutionTest {
    @Test fun longScriptCanBeTakenOverBetweenStepsAndOldScriptStops() = runTest {
        val firstStep = kotlinx.coroutines.CompletableDeferred<Unit>()
        val nextStep = kotlinx.coroutines.CompletableDeferred<Unit>()
        var continued = false
        val web = com.meixu6693.dshdeck.core.tool.ScriptWebPort { bridge ->
            bridge.call("snapshot", kotlinx.serialization.json.JsonObject(emptyMap()))
            firstStep.complete(Unit)
            nextStep.await()
            bridge.call("snapshot", kotlinx.serialization.json.JsonObject(emptyMap()))
            continued = true
            com.meixu6693.dshdeck.core.cap.web.ScriptRun.Done(null)
        }
        val control = ManualControl()
        val tools = toolDispatcher(FakeScreen(), web = web).also { it.manualControl = control }
        tools.execute(Part.ToolCall("nav", "web_navigate", """{"url":"https://example.com"}"""))
        val executor = ActionExecutor(tools, OperationGuards(), null, gate = {},
            recorder = ActionRecorder(com.meixu6693.dshdeck.core.run.record.RunSink.NONE), autonomous = true)
        val script = async {
            executor.run(Part.ToolCall("script", com.meixu6693.dshdeck.core.testing.WEB_SCRIPT_TOOL, """{"code":"wait"}"""), Origin.Model(1))
        }
        firstStep.await()
        assertTrue(control.begin(timeoutMs = 100))
        control.end()
        nextStep.complete(Unit)
        val result = script.await() as ActionOutcome.Ran
        assertEquals(kotlinx.serialization.json.JsonPrimitive(ManualControl.CHANGED), result.exec.content["error"])
        org.junit.Assert.assertFalse(continued)
        assertTrue(executor.run(Part.ToolCall("fresh", "web_observe", "{}"), Origin.Model(2)) is ActionOutcome.Ran)
    }

    @Test fun everyActionOriginNeedsAFreshScreenAfterManualControl() = runTest {
        for (origin in listOf(Origin.Model(1), Origin.Batch(1), Origin.Script(1), Origin.Replay)) {
            var taps = 0
            val screen = object : ScreenPort by FakeScreen() {
                override suspend fun tapXY(x: Int, y: Int): ActionResult {
                    taps++
                    return ActionResult.Ok(changed = true)
                }
            }
            val control = ManualControl()
            val tools = toolDispatcher(screen).also { it.manualControl = control }
            val recorder = ActionRecorder(object : com.meixu6693.dshdeck.core.run.record.RunSink {
                override fun event(e: com.meixu6693.dshdeck.core.run.record.RunEvent) = Unit
            })
            val executor = ActionExecutor(tools, OperationGuards(), null, gate = {}, recorder = recorder, autonomous = true)
            val tap = Part.ToolCall("tap", "phone_tap", """{"x":50,"y":50}""")
            assertTrue(control.begin())
            control.end()
            val refused = executor.run(tap, origin)
            assertTrue("$origin: $refused", refused is ActionOutcome.Refused)
            assertEquals(ManualControl.CHANGED, (refused as ActionOutcome.Refused).code)
            assertEquals(0, taps)
            tools.execute(Part.ToolCall("read", "phone_observe", "{}"))
            assertTrue(executor.run(tap, origin) is ActionOutcome.Ran)
            assertEquals(1, taps)
        }
    }

    @Test fun listAppsAfterManualReturnWorksWithoutRefreshingObserverOrUnlockingInput() = runTest {
        var taps = 0
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun tapXY(x: Int, y: Int): ActionResult {
                taps++
                return ActionResult.Ok(changed = true)
            }
        }
        val control = ManualControl()
        val tools = toolDispatcher(screen).also { it.manualControl = control }
        val executor = ActionExecutor(
            tools, OperationGuards(), null, gate = {},
            recorder = ActionRecorder(com.meixu6693.dshdeck.core.run.record.RunSink.NONE),
            autonomous = true,
        )
        assertTrue(control.begin())
        control.end()

        val listed = tools.execute(Part.ToolCall("apps", "phone_list_apps", "{}"))
        assertEquals(kotlinx.serialization.json.JsonPrimitive(true), listed.content["ok"])

        val tap = Part.ToolCall("tap", "phone_tap", """{"x":50,"y":50}""")
        val refused = executor.run(tap, Origin.Model(1))
        assertTrue("$refused", refused is ActionOutcome.Refused)
        assertEquals(ManualControl.CHANGED, (refused as ActionOutcome.Refused).code)
        assertEquals(0, taps)

        tools.execute(Part.ToolCall("read", "phone_observe", "{}"))
        assertTrue(executor.run(tap, Origin.Model(2)) is ActionOutcome.Ran)
        assertEquals(1, taps)
    }

    @Test fun explicitLaunchAfterManualReturnNeedsTrustedPermitAndStillNeedsObservation() = runTest {
        val screen = FakeScreen()
        val control = ManualControl()
        val tools = toolDispatcher(screen).also { it.manualControl = control }
        val executor = ActionExecutor(
            tools, OperationGuards(), null, gate = {},
            recorder = ActionRecorder(com.meixu6693.dshdeck.core.run.record.RunSink.NONE),
            autonomous = true,
        )
        assertTrue(control.begin())
        control.end()
        val launch = Part.ToolCall("launch", "phone_launch_app", """{"package":"com.x"}""")

        val refused = executor.run(launch, Origin.Model(1))
        assertTrue("$refused", refused is ActionOutcome.Refused)
        assertEquals(ManualControl.CHANGED, (refused as ActionOutcome.Refused).code)
        assertEquals(0, screen.calls.count { it.startsWith("open ") })

        val admission = PhoneCallAdmission("u.turn", { true }, androidUse = true, cuaApplicationId = "a".repeat(64))
        val stale = PhoneLaunchRecovery(admission, "com.x", 0, "phone_launch_app", control.version - 1)
        val staleResult = withContext(admission + stale) { executor.run(launch, Origin.Model(2)) }
        assertTrue("$staleResult", staleResult is ActionOutcome.Refused)
        assertEquals("must match current manual generation", 0, screen.calls.count { it.startsWith("open ") })

        val wrongTarget = PhoneLaunchRecovery(admission, "com.other", 0, "phone_launch_app", control.version)
        val wrongResult = withContext(admission + wrongTarget) { executor.run(launch, Origin.Model(3)) }
        assertTrue("$wrongResult", wrongResult is ActionOutcome.Refused)
        assertEquals(0, screen.calls.count { it.startsWith("open ") })

        val noIdentity = PhoneCallAdmission("u.turn", { true }, androidUse = true, cuaApplicationId = null)
        val noIdentityPermit = PhoneLaunchRecovery(noIdentity, "com.x", 0, "phone_launch_app", control.version)
        val noIdentityResult = withContext(noIdentity + noIdentityPermit) { executor.run(launch, Origin.Model(4)) }
        assertTrue("$noIdentityResult", noIdentityResult is ActionOutcome.Refused)
        assertEquals(0, screen.calls.count { it.startsWith("open ") })

        val permit = PhoneLaunchRecovery(admission, "com.x", 0, "phone_launch_app", control.version)
        val launched = withContext(admission + permit) { executor.run(launch, Origin.Model(5)) }
        assertTrue("$launched", launched is ActionOutcome.Ran)
        assertEquals(1, screen.calls.count { it.startsWith("open ") })

        val tap = Part.ToolCall("tap", "phone_tap", """{"x":50,"y":50}""")
        val stillRefused = executor.run(tap, Origin.Model(6))
        assertTrue("launch must not refresh the observer: $stillRefused", stillRefused is ActionOutcome.Refused)
        tools.execute(Part.ToolCall("read", "phone_observe", "{}"))
        assertTrue(executor.run(tap, Origin.Model(7)) is ActionOutcome.Ran)
    }

    @Test fun failedUnreadableProtectedOrEmptyObservationsNeverRefreshObserver() = runTest {
        val snapshots = listOf(
            ScreenSnapshot("empty", null, emptyList(), 1080, 2400, hasWindow = false),
            ScreenSnapshot("unreadable", null, emptyList(), 1080, 2400, unreadableApp = "com.x"),
            ScreenSnapshot("protected", "com.x", emptyList(), 1080, 2400, protected = true),
            ScreenSnapshot("changed", "com.x", emptyList(), 1080, 2400, changedDuringRead = true),
            ScreenSnapshot("capture", "com.x", emptyList(), 1080, 2400, captureError = "display_capture_unavailable"),
        )
        for (mode in snapshots) {
            var taps = 0
            var current: ScreenSnapshot? = mode
            val fallback = FakeScreen()
            val screen = object : ScreenPort by FakeScreen() {
                override suspend fun snapshot(): ScreenSnapshot = current ?: fallback.snapshot()
                override suspend fun tapXY(x: Int, y: Int): ActionResult {
                    taps++
                    return ActionResult.Ok(changed = true)
                }
            }
            val control = ManualControl()
            val tools = toolDispatcher(screen).also { it.manualControl = control }
            val executor = ActionExecutor(
                tools, OperationGuards(), null, gate = {},
                recorder = ActionRecorder(com.meixu6693.dshdeck.core.run.record.RunSink.NONE),
                autonomous = true,
            )
            assertTrue(control.begin())
            control.end()
            tools.execute(Part.ToolCall("read", "phone_observe", "{}"))
            val tap = Part.ToolCall("tap", "phone_tap", """{"x":50,"y":50}""")
            val refused = executor.run(tap, Origin.Model(1))
            assertTrue("${mode.snapshotId}: $refused", refused is ActionOutcome.Refused)
            assertEquals("${mode.snapshotId}", 0, taps)
            current = null
            tools.execute(Part.ToolCall("read", "phone_observe", "{}"))
            assertTrue("${mode.snapshotId}", executor.run(tap, Origin.Model(2)) is ActionOutcome.Ran)
            assertEquals(1, taps)
        }
    }
}
