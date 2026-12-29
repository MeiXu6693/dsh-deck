package com.meixu6693.dshdeck.core.agent

import com.meixu6693.dshdeck.core.action.ConfirmChoice
import com.meixu6693.dshdeck.core.action.OutwardPacing
import com.meixu6693.dshdeck.core.assembly.harnessPhoneDispatcher
import com.meixu6693.dshdeck.core.run.Attendance
import com.meixu6693.dshdeck.core.run.InputReceipt
import com.meixu6693.dshdeck.core.run.LocalInteraction
import com.meixu6693.dshdeck.core.run.RunId
import com.meixu6693.dshdeck.core.run.RunInbox
import com.meixu6693.dshdeck.core.run.RunInput
import com.meixu6693.dshdeck.core.run.RunOrigin
import com.meixu6693.dshdeck.core.run.RunProvenance
import com.meixu6693.dshdeck.core.run.RunSpec
import com.meixu6693.dshdeck.core.run.record.RunEvent
import com.meixu6693.dshdeck.core.run.record.RunSink
import com.meixu6693.dshdeck.core.safety.gate.ConfirmationRequest
import com.meixu6693.dshdeck.core.safety.gate.IrrevAction
import com.meixu6693.dshdeck.core.screen.uistate.ActionResult
import com.meixu6693.dshdeck.core.screen.uistate.ScreenPort
import com.meixu6693.dshdeck.core.screen.user.ScreenLine
import com.meixu6693.dshdeck.core.screen.user.UserScreen
import com.meixu6693.dshdeck.core.screen.user.UserScreenSource
import com.meixu6693.dshdeck.core.tool.FakeScreen
import com.meixu6693.dshdeck.core.tool.ToolExecution
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class HarnessRunTest {
    private val spec = RunSpec(RunId("test"), "current input", "thread")
    private val inbox = RunInbox()
    private val events = mutableListOf<RunEvent>()
    private val request = ConfirmationRequest(IrrevAction.other, "test", "read screen", null, "example")
    private val emptyArgs = JsonObject(emptyMap())
    private val done = TaskState.Succeeded("done")
    private val ToolExecution.errorCode get() = content["error"]?.jsonPrimitive?.content

    private fun session(
        run: RunSpec = spec,
        steps: Int = 5,
        screens: UserScreenSource? = null,
        screen: ScreenPort = FakeScreen(),
        agent: ExternalAgent,
    ) = HarnessRun(
        agent, harnessPhoneDispatcher(run, screen), gate = {}, interaction = LocalInteraction,
        selfPackage = "test.app", outwardPacing = OutwardPacing.Off, maxSteps = steps,
        inputTimeoutMs = 5000, confirmTimeoutMs = 5000, userScreens = screens,
        sink = object : RunSink { override fun event(e: RunEvent) { events += e } }, trace = null,
    )

    @Test fun screenReferencesOnlyExposeAvailableLocalAttachments() = runTest {
        val sizes = mutableListOf<String>()
        val source = object : UserScreenSource {
            override suspend fun screen(id: String) = UserScreen(
                if (id == "other") "elsewhere" else id, 0L, "app", "App",
                blocked = id == "blocked", lines = listOf(ScreenLine("private screen text", 1, 2)),
            )
            override suspend fun image(id: String): ByteArray = error("must not load image bytes")
            override suspend fun imageSize(id: String): Long? {
                sizes += id
                return if (id == "ok") 2048L else null
            }
        }
        val run = spec.copy(goal = "[[screen:blocked]]\n[[screen:missing]]\n[[screen:other]]\n[[screen:ok]]\ncaption")
        val local = session(run, screens = source) { turn ->
            val parts = AttachmentLines.parse(turn.prompt)
            assertTrue(parts.words.contains("caption"))
            assertFalse(parts.words.contains("private screen text"))
            assertEquals(listOf("/workspace/screens/ok.jpg" to "2 KB"), parts.files)
            done
        }
        assertEquals(done, local.run(run, inbox))
        assertEquals(listOf("missing", "ok"), sizes)
        sizes.clear()
        val remote = run.copy(provenance = RunProvenance(RunOrigin.Mcp))
        val task = session(remote, screens = source) { turn ->
            assertEquals(remote.goal, turn.prompt)
            done
        }
        assertEquals(done, task.run(remote, RunInbox()))
        assertTrue(sizes.isEmpty())
    }

    @Test fun cancellationBeforeBindingPreventsStartingTheAgent() = runTest {
        assertEquals(InputReceipt.Accepted, inbox.cancel())
        val run = session { throw AssertionError("cancelled before start") }
        assertEquals(TaskState.Cancelled, run.run(spec, inbox))
        assertEquals(TaskState.Cancelled, run.state.value)
        assertEquals("cancelled", events.filterIsInstance<RunEvent.TaskEnded>().single().outcome)
        assertEquals(InputReceipt.Closed, inbox.cancel())
    }

    @Test fun onlyTheCurrentTurnMayActOrChangeThePreview() = runTest {
        val turns = mutableListOf<ExternalTurn>()
        val run = session { turn ->
            turns += turn
            if (turns.size == 1) {
                assertEquals(InputReceipt.Accepted, inbox.steerCurrent("m2", "second input"))
                assertEquals("task_paused", turn.call("phone_back", emptyArgs).errorCode)
            } else {
                val old = turns.first()
                assertEquals("task_paused", old.call("phone_back", emptyArgs).errorCode)
                assertFalse(old.approve(request))
                old.activity("late", "obsolete", false)
            }
            done
        }
        assertEquals(done, run.run(spec, inbox))
        assertEquals(listOf(spec.goal, "second input"), turns.map { it.prompt })
        assertEquals(1, events.filterIsInstance<RunEvent.State>().count { it.name == "steer_received" })
        assertTrue(events.none { it is RunEvent.Activity || it is RunEvent.ToolResult })
        turns.last().preview("obsolete")
        assertEquals(done, run.state.value)
        assertFalse(turns.last().approve(request))
        assertEquals("task_paused", turns.last().call("phone_back", emptyArgs).errorCode)
    }

    @Test fun messagesDuringPhoneActionAreDeliveredVerbatimAfterItsResult() = runTest {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var backs = 0
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun back(): ActionResult {
                entered.complete(Unit)
                release.await()
                backs++
                return ActionResult.Ok(changed = true)
            }
        }
        val prompts = mutableListOf<String>()
        val run = session(screen = screen) { turn ->
            prompts += turn.prompt
            if (prompts.size == 1) {
                assertNull(turn.call("phone_back", emptyArgs).errorCode)
                assertEquals("task_paused", turn.call("phone_back", emptyArgs).errorCode)
            }
            done
        }
        val pending = async { run.run(spec, inbox) }
        entered.await()
        assertEquals(InputReceipt.Accepted, inbox.send(RunInput.Steer("m1", "请再看一遍\n原样保留")))
        assertEquals(InputReceipt.Accepted, inbox.send(RunInput.Steer("m2", "回到首页")))
        release.complete(Unit)
        assertEquals(done, pending.await())
        assertEquals(1, backs)
        assertEquals(listOf(spec.goal, "请再看一遍\n原样保留\n回到首页"), prompts)
        val result = events.filterIsInstance<RunEvent.ToolResult>().single()
        val steers = events.filterIsInstance<RunEvent.State>().filter { it.name == "steer_received" }
        assertEquals(listOf("m1", "m2"), steers.map { it.detail })
        assertTrue(events.indexOf(result) < events.indexOf(steers.first()))
        assertTrue(inbox.nextTaskMessages().isEmpty())
        assertEquals(InputReceipt.NextTask, inbox.send(RunInput.Steer("m3", "新任务")))
    }

    @Test fun remoteUpdatesBeforeReturnReachOnlyThisTask() = runTest {
        val remote = spec.copy(provenance = RunProvenance(RunOrigin.Mcp, Attendance.Reachable))
        val prompts = mutableListOf<String>()
        val run = session(remote) { turn ->
            prompts += turn.prompt
            if (prompts.size == 1) assertEquals(InputReceipt.Accepted, inbox.steerCurrent("remote-1", "只整理今天"))
            done
        }
        assertEquals(done, run.run(remote, inbox))
        assertEquals(listOf(remote.goal, "只整理今天"), prompts)
        val update = events.filterIsInstance<RunEvent.State>().single { it.name == "steer_received" }
        assertEquals("remote-1", update.detail)
        assertEquals(InputReceipt.Closed, inbox.steerCurrent("remote-2", "迟到"))
        assertTrue(inbox.handoffUnconsumed().isEmpty())
    }

    @Test fun inboxCancellationEndsTheTaskExactlyOnce() = runTest {
        val entered = CompletableDeferred<Unit>()
        val run = session {
            entered.complete(Unit)
            awaitCancellation()
        }
        val pending = async { run.run(spec, inbox) }
        entered.await()
        assertEquals(InputReceipt.Accepted, inbox.send(RunInput.Cancel))
        assertEquals(TaskState.Cancelled, pending.await())
        assertEquals(TaskState.Cancelled, run.state.value)
        assertEquals("cancelled", events.filterIsInstance<RunEvent.TaskEnded>().single().outcome)
    }

    @Test fun callbacksAreRejectedWhileCancelledAgentIsStillCleaningUp() = runTest {
        val started = CompletableDeferred<ExternalTurn>()
        val cleaning = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val run = session { turn ->
            started.complete(turn)
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) {
                    cleaning.complete(Unit)
                    finish.await()
                }
            }
        }
        val task = async { run.run(spec, inbox) }
        val turn = started.await()
        try {
            assertEquals(InputReceipt.Accepted, inbox.cancel())
            cleaning.await()
            val before = run.state.value
            turn.activity("read", "stale", false)
            turn.preview("stale")
            assertEquals(before, run.state.value)
            assertFalse(turn.approve(request))
            assertEquals("task_paused", turn.call("phone_back", emptyArgs).errorCode)
            assertTrue(events.none { it is RunEvent.Activity || it is RunEvent.ToolResult })
            assertNull(run.activeAsk)
        } finally {
            finish.complete(Unit)
        }
        assertEquals(TaskState.Cancelled, task.await())
    }

    @Test fun unknownToolCannotConsumeTheLastPhoneStep() = runTest {
        val run = session(steps = 1) { turn ->
            assertEquals(harnessPhoneToolSpecs().map { it.name }.toSet(), turn.tools.map { it.name }.toSet())
            assertEquals("unknown_tool", turn.call("other_tool", emptyArgs).errorCode)
            assertNull(turn.call("phone_list_apps", emptyArgs).errorCode)
            assertEquals("step_limit", turn.call("phone_list_apps", emptyArgs).errorCode)
            done
        }
        val result = run.run(spec, inbox)
        assertEquals(FailKind.StepLimit, (result as TaskState.Failed).kind)
        assertEquals("phone_list_apps", events.filterIsInstance<RunEvent.ToolResult>().single().tool)
    }

    @Test fun approvalMatchesTheActiveQuestion() = runTest {
        val run = session { turn ->
            assertEquals(ConfirmChoice.Once, turn.choosePhonePermission(request))
            done
        }
        val task = async { run.run(spec, inbox) }
        run.state.first { it is TaskState.WaitingConfirmation }
        val current = checkNotNull(run.activeAsk).askId
        assertEquals(InputReceipt.NoPendingInteraction, inbox.send(RunInput.Confirm(ConfirmChoice.Once, "wrong")))
        assertEquals(InputReceipt.Accepted, inbox.send(RunInput.Confirm(ConfirmChoice.Once, current)))
        assertEquals(done, task.await())
        assertNull(run.activeAsk)
        assertEquals(InputReceipt.Closed, inbox.send(RunInput.Confirm(ConfirmChoice.Once, current)))
    }

    @Test fun cancellationClearsPendingApproval() = runTest {
        val run = session { turn -> turn.approve(request); done }
        val task = async { run.run(spec, inbox) }
        run.state.first { it is TaskState.WaitingConfirmation }
        assertEquals(InputReceipt.Accepted, inbox.cancel())
        assertEquals(TaskState.Cancelled, task.await())
        assertNull(run.activeAsk)
        assertEquals(TaskState.Cancelled, run.state.value)
    }

    @Test fun remoteAndUnattendedRequestsCannotSelfApprove() = runTest {
        for (source in listOf(RunProvenance(RunOrigin.Mcp), RunProvenance(attendance = Attendance.Unattended))) {
            val remote = spec.copy(provenance = source)
            val run = session(remote) { turn ->
                assertEquals(ConfirmChoice.Deny, turn.choosePhonePermission(request))
                done
            }
            assertEquals(done, run.run(remote, RunInbox()))
            assertNull(run.activeAsk)
        }
    }
}
