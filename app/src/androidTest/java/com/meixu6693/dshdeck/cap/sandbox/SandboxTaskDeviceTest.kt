package com.meixu6693.dshdeck.cap.sandbox

import com.meixu6693.dshdeck.DeviceTaskState
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.meixu6693.dshdeck.cap.phone.a11y.DeviceSupport
import com.meixu6693.dshdeck.cap.phone.a11y.DeviceSupport.pollUntil
import com.meixu6693.dshdeck.cap.phone.a11y.DeviceSupport.sh
import com.meixu6693.dshdeck.core.agent.TaskState
import com.meixu6693.dshdeck.core.cap.sandbox.SandboxStatus
import com.meixu6693.dshdeck.task.ScriptedAgent
import com.meixu6693.dshdeck.task.TaskService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import com.meixu6693.dshdeck.task.testTasks

/**
 * 通过脚本客户端检查当前任务工作区的真实命令输出。真实 DSH 请求仅由 liveSandbox 参数显式启用。
 */
@RunWith(AndroidJUnit4::class)
class SandboxTaskDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val agent = ScriptedAgent()
    private val watch = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Before fun setUp() {
        assumeTrue("sandbox not installed", SandboxState.get(context).status.value is SandboxStatus.Ready)
        DeviceSupport.shell()
        DeviceSupport.service()
        sh("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS")
        testTasks.evalHooks.agent = { _, _ -> agent }
    }

    @After fun tearDown() {
        watch.cancel()
        TaskService.cancel(context)
        pollUntil(15_000) { DeviceTaskState.busy.value.takeIf { !it } }
        testTasks.evalHooks.agent = null
    }

    private fun awaitEnd(timeoutMs: Long = 60_000): TaskState? =
        pollUntil(timeoutMs) { DeviceTaskState.state.value.takeIf { it is TaskState.Succeeded || it is TaskState.Failed || it is TaskState.Cancelled } }

    @Test fun scriptedClientRunsCommandInTaskWorkspace() {
        val conversation = "sandbox-task-${UUID.randomUUID()}"
        val key = WorkspaceKey.Conversation(conversation)
        val sandbox = AndroidSandbox(context, SandboxState.get(context))
        TaskService.start(context, "把 1 到 10 加起来", conversation)
        agent.awaitCall()
        agent.step { turn ->
            turn.activity("write", "sum.py", false)
            val write = sandbox.run(key.wire, listOf("sh", "-c", "printf '%s\n' 'print(sum(range(1, 11)))' > sum.py"), null, 15_000) {}
            check(write.exitCode == 0) { "Could not prepare sum.py" }
            turn.activity("bash", "python3 sum.py", false)
            val command = sandbox.run(key.wire, listOf("python3", "sum.py"), null, 15_000) {}
            check(command.exitCode == 0 && !command.timedOut)
            command.output
        }
        assertEquals("55\n", agent.awaitCall().result)
        val activity = requireNotNull(DeviceTaskState.runs.value.single { it.conversationId == conversation })
        assertTrue(activity.activities.value.any { it.label == "bash" && it.target == "python3 sum.py" })
        agent.answer("55")
        val end = awaitEnd()
        assertTrue("$end", end is TaskState.Succeeded && "55" in end.answer)
    }

    /** Requests a real DSH session only with -e liveSandbox 1. */
    @Test fun liveModelUsesSandboxForArithmetic() {
        assumeTrue("pass -e liveSandbox 1 to run", args.getString("liveSandbox") == "1")
        testTasks.evalHooks.agent = null
        val conversation = "sandbox-live-${UUID.randomUUID()}"
        val tools = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        watch.launch(start = CoroutineStart.UNDISPATCHED) {
            val run = DeviceTaskState.runs.first { active -> active.any { it.conversationId == conversation } }
                .single { it.conversationId == conversation }
            run.activities.collect { events -> events.forEach { tools.add(it.label) } }
        }
        TaskService.start(context, "用命令行计算 1 到 100 的平方和。", conversation)
        val end = awaitEnd(300_000)
        Log.i(TAG, "DSH activity kinds: " + tools.size)
        assertTrue("Unexpected result", end is TaskState.Succeeded && "338350" in end.answer)
        assertTrue("Expected recorded tool activity", tools.isNotEmpty())
    }

    private companion object {
        const val TAG = "SandboxTaskDeviceTest"
    }
}
