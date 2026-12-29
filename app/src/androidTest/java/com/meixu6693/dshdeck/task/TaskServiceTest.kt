package com.meixu6693.dshdeck.task

import org.junit.Rule
import com.meixu6693.dshdeck.ChineseUi
import com.meixu6693.dshdeck.DeviceTaskState
import android.content.Context
import android.os.PowerManager
import android.view.Display
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.meixu6693.dshdeck.cap.phone.a11y.DeviceSupport
import com.meixu6693.dshdeck.cap.phone.a11y.DeviceSupport.SETTINGS
import com.meixu6693.dshdeck.cap.phone.a11y.DeviceSupport.pollUntil
import com.meixu6693.dshdeck.cap.phone.a11y.DeviceSupport.sh
import com.meixu6693.dshdeck.core.agent.TaskState
import com.meixu6693.dshdeck.shell.IDeckShell
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Ignore
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 真机测试:用脚本客户端驱动 TaskService,在虚拟屏上打开系统设置,检验常亮、静音、被挪走暂停与锁屏等待。
 * 需要内置助手在运行、Deck 无障碍服务已开启。
 */
@RunWith(AndroidJUnit4::class)
class TaskServiceTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var shell: IDeckShell
    // One script per task, with an independent request sequence.
    private val agents = List(MAX_TASKS) { ScriptedAgent() }
    /** 工厂在任务服务的线程上读它。 */
    @Volatile private var started = 0
    /** 最近一次 [start] 使用的客户端。 */
    private val agent: ScriptedAgent get() = agents[maxOf(0, started - 1)]

    private fun start(goal: String) {
        started++
        TaskService.start(context, goal)
    }
    private var settingsTask = -1
    private lateinit var priorAudio: String

    @Before
    fun setUp() {
        shell = DeviceSupport.shell()
        DeviceSupport.service()
        sh("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS")
        priorAudio = shell.getAudioMode(SETTINGS)!!
        testTasks.evalHooks.agent = { _, _ -> agent }
    }

    @After
    fun tearDown() {
        TaskService.cancel(context)
        pollUntil(10_000) { DeviceTaskState.state.value.takeIf { !it.running() } }
        pollUntil(10_000) { DeviceTaskState.busy.value.takeIf { !it } }
        // 测试中途失败时设置可能还留在主屏:只结束这个测试自己挪过去的任务
        if (settingsTask >= 0 && shell.topTaskId(Display.DEFAULT_DISPLAY) == settingsTask) sh("am force-stop $SETTINGS")
        testTasks.evalHooks.agent = null
    }

    private fun TaskState.running() = this !is TaskState.Succeeded && this !is TaskState.Failed && this !is TaskState.Cancelled

    /** 开任务并让它在虚拟屏上打开设置,返回虚拟屏编号;此时模型正等着第二步。 */
    private fun startWithSettingsOpen(): Int {
        start("测试任务")
        assertEquals(1, agent.awaitCall().number)
        agent.feed("phone_launch_app", """{"package":"$SETTINGS"}""")
        assertEquals(2, agent.awaitCall().number)
        val displayId = testTasks.agentDisplayId.value
        assertTrue(displayId > 0)
        settingsTask = shell.topTaskId(displayId)
        assertTrue(settingsTask >= 0)
        return displayId
    }

    /** 等待 DSH 提交最终回答。[appOpened] 只为调用处读起来清楚。 */
    private fun finishAndAwait(@Suppress("UNUSED_PARAMETER") appOpened: Boolean = true) {
        agent.answer("done")
        val end = pollUntil(15_000) { DeviceTaskState.state.value.takeIf { !it.running() } }
        assertTrue("$end", end is TaskState.Succeeded && end.answer == "done" && !end.doubtful)
        // 状态先一步变成结束,恢复声音等收尾做完后 busy 才变回 false
        pollUntil(10_000) { DeviceTaskState.busy.value.takeIf { !it } }
    }

    private fun awaitState(predicate: (TaskState) -> Boolean): TaskState =
        pollUntil(10_000) { DeviceTaskState.state.value.takeIf(predicate) } ?: error("state never matched: ${DeviceTaskState.state.value}")

    private fun deckScreenLock(): String? =
        sh("dumpsys power").lines().map { it.trim() }.firstOrNull { "'Deck:task'" in it }

    @Test
    fun answerHandedOverWithoutReview() {
        start("测试任务")
        assertEquals(1, agent.awaitCall().number)
        agent.feed("phone_observe")
        assertEquals(2, agent.awaitCall().number)
        agent.answer("电量是 9731 毫安时")
        val end = pollUntil(15_000) { DeviceTaskState.state.value.takeIf { !it.running() } }
        assertTrue("$end", end is TaskState.Succeeded && end.answer == "电量是 9731 毫安时" && !end.reviewed && !end.verified && end.unconfirmed.isEmpty())
        assertEquals("No extra turn for review", 2, agent.callCount)
        pollUntil(10_000) { DeviceTaskState.busy.value.takeIf { !it } }
    }

    /** 不打开 App 的任务不建虚拟屏:读屏是空屏并提示先 phone_launch_app,写操作失败 no_app_open,没有画面。 */
    @Test
    fun noDisplayUntilLaunchApp() {
        start("你好")
        assertEquals(1, agent.awaitCall().number)
        agent.feed("phone_observe")
        val second = agent.awaitCall()
        assertTrue(second.result, "Start with phone_launch_app" in second.result)
        agent.feed("phone_tap", """{"x":500,"y":500}""")
        val third = agent.awaitCall()
        assertTrue(third.result, "no_app_open" in third.result)
        assertEquals(-1, testTasks.agentDisplayId.value)
        assertEquals(null, DeviceTaskState.frames.value)
        assertEquals(null, DeviceTaskState.runs.value.single().phoneFrames.value)
        finishAndAwait(appOpened = false)
        assertEquals(-1, testTasks.agentDisplayId.value)

        // 第一次 phone_launch_app 才建屏,而且只建一块。第二个任务有它自己的脚本客户端,调用从 1 数起
        start("测试任务")
        assertEquals(1, agent.awaitCall().number)
        assertEquals(-1, testTasks.agentDisplayId.value)
        agent.feed("phone_launch_app", """{"package":"$SETTINGS"}""")
        assertEquals(2, agent.awaitCall().number)
        val first = testTasks.agentDisplayId.value
        assertTrue(first > 0)
        settingsTask = shell.topTaskId(first)
        agent.feed("phone_launch_app", """{"package":"$SETTINGS"}""")
        assertEquals(3, agent.awaitCall().number)
        assertEquals(first, testTasks.agentDisplayId.value)
        assertNotNull(pollUntil(5_000) { DeviceTaskState.frames.value })
        val run = DeviceTaskState.runs.value.single()
        val preview = requireNotNull(pollUntil(5_000) { run.phoneFrames.value })
        assertTrue(!preview.isRecycled && preview.width > 0 && preview.height > 0)
        finishAndAwait()
        assertEquals(-1, testTasks.agentDisplayId.value)
        assertEquals(null, run.phoneFrames.value)
    }

    @Test
    fun openingSameAppPauses() {
        val displayId = startWithSettingsOpen()
        // 静音在旁路协程里跟着打开的 App 做,稍等
        assertEquals("ignore", pollUntil(5_000) { shell.getAudioMode(SETTINGS)?.takeIf { it == "ignore" } } ?: shell.getAudioMode(SETTINGS))

        // 模拟用户在主屏打开了同一个 App:任务被挪到主屏
        assertTrue(shell.moveTask(settingsTask, Display.DEFAULT_DISPLAY))
        // 模型还在「推理」(没走到 gate)时就应立即显示暂停
        assertEquals(TaskState.Held(TaskGate.paused(TaskGate.MOVED_AWAY)), awaitState { it is TaskState.Held })
        agent.feed("phone_back")
        assertEquals(TaskState.Held(TaskGate.paused(TaskGate.MOVED_AWAY)), awaitState { it is TaskState.Held })
        // 暂停期间不自动挪回
        Thread.sleep(1_500)
        assertEquals(settingsTask, shell.topTaskId(Display.DEFAULT_DISPLAY))

        TaskService.resume(context)
        assertEquals(3, agent.awaitCall().number)
        assertEquals(settingsTask, pollUntil(5_000) { shell.topTaskId(displayId).takeIf { it == settingsTask } })
        assertTrue(shell.topTaskId(Display.DEFAULT_DISPLAY) != settingsTask)

        finishAndAwait()
        assertEquals(priorAudio, shell.getAudioMode(SETTINGS))
    }

    /**
     * 只看 dumpsys power,不改任何全局设置:临时关掉「插 USB 常亮」去等真实熄屏超时,
     * 在上次用户操作已久时会让主屏立刻熄灭并上锁(实测踩过),无人值守时不可接受。
     * 锁被系统禁用(例如后台限制)时 dumpsys 会标 DISABLED,这里一并排除。
     */
    @Test
    fun keepsScreenOnDuringTask() {
        startWithSettingsOpen()
        val line = deckScreenLock()
        assertNotNull("Deck holds no screen wake lock while running", line)
        // 有的系统在类型前加锁对象编号(mLock:<id>),只认类型字样
        // 只保持亮屏、允许系统调暗,不锁在全亮
        assertTrue(line!!, "SCREEN_DIM_WAKE_LOCK" in line)
        assertFalse(line, "DISABLED" in line)
        val summary = sh("dumpsys power").lines().map { it.trim() }.first { it.startsWith("mWakeLockSummary=") }
        // 摘要是位掩码(0x..),AOSP 的 WAKE_LOCK_SCREEN_DIM = 1 shl 2;部分版本打印成文字
        val bits = Regex("0x([0-9a-fA-F]+)").find(summary)?.groupValues?.get(1)?.toInt(16)
        assertTrue(summary, if (bits != null) bits and (1 shl 2) != 0 else "SCREEN_DIM" in summary)

        finishAndAwait()
        val released = pollUntil(3_000) { if (deckScreenLock() == null) true else null }
        assertTrue("screen wake lock still held after the task: ${deckScreenLock()}", released == true)
    }

    /** 客户端还在等待首次请求时就要持有屏幕唤醒锁。 */
    @Test
    fun keepsScreenOnWhilePreparing() {
        val opening = kotlinx.coroutines.CompletableDeferred<Unit>()
        testTasks.evalHooks.agent = { _, _ ->
            com.meixu6693.dshdeck.core.agent.ExternalAgent { turn ->
                opening.await()
                agent.run(turn)
            }
        }
        start("测试任务")
        val held = pollUntil(5_000) { deckScreenLock() }
        opening.complete(Unit)
        assertNotNull("Deck holds no screen wake lock while preparing", held)
        assertEquals(1, agent.awaitCall().number)
        finishAndAwait()
    }

    @Test
    fun stopLeavesASummaryAsTheAnswer() {
        startWithSettingsOpen()
        val conversation = DeviceTaskState.conversationId.value!!
        TaskService.cancel(context)
        assertEquals(TaskState.Cancelled, awaitState { !it.running() })
        val runId = pollUntil(5_000) { DeviceTaskState.endedRunIds.value[conversation] }!!
        val store = com.meixu6693.dshdeck.chat.ConversationStore.shared(context)
        val turn = pollUntil(15_000) {
            store.turns(conversation).lastOrNull { it.runId == runId && it.outcome.startsWith("已经停下,停止前做了这些:") }
        } ?: error("Missing summary for stopped turn")
        assertEquals("cancelled", turn.status)
        assertTrue(turn.outcome, "打开 App" in turn.outcome)
        assertEquals("No extra turn for a summary", 2, agent.callCount)
        assertNotNull(pollUntil(5_000) { DeviceTaskState.summarizing.value.takeIf { runId !in it } })
        pollUntil(10_000) { DeviceTaskState.busy.value.takeIf { !it } }
    }

    // 绝不能在无人值守时启用:它会发 KEYCODE_SLEEP 让手机熄屏上锁,只有人能输入密码解锁。
    // 只在用户本人在场、准备好解锁时手动去掉 @Ignore 运行。
    @Ignore("needs user to unlock: pressing power locks the phone and only a person can unlock it")
    @Test
    fun lockPausesAndUnlockResumes() {
        startWithSettingsOpen()
        sh("input keyevent KEYCODE_SLEEP")
        agent.feed("phone_back")
        assertEquals(TaskState.Held(TaskGate.LOCKED), awaitState { it == TaskState.Held(TaskGate.LOCKED) })
        // 由人解锁;解锁后应自动继续,不需要点继续
        val resumed = pollUntil(120_000) { DeviceTaskState.state.value.takeIf { it is TaskState.Running } }
        assertNotNull(resumed)
        assertEquals(3, agent.awaitCall().number)
        finishAndAwait()
    }

    @Test
    fun uiTaskStillWaitsForManualUnlock() {
        val power = context.getSystemService(PowerManager::class.java)
        try {
            start("测试普通任务")
            assertEquals(1, agent.awaitCall().number)
            sh("input keyevent KEYCODE_SLEEP")
            assertNotNull("screen did not turn off", pollUntil(5_000) { true.takeIf { !power.isInteractive } })

            agent.feed("phone_launch_app", """{"package":"$SETTINGS"}""")
            assertEquals(TaskState.Held(TaskGate.LOCKED), awaitState { it == TaskState.Held(TaskGate.LOCKED) })
            Thread.sleep(1_500)
            assertEquals("ordinary task attempted unattended unlock", TaskState.Held(TaskGate.LOCKED), DeviceTaskState.state.value)
        } finally {
            sh("input keyevent KEYCODE_WAKEUP")
        }
    }

    private companion object {
        const val MAX_TASKS = 4
    }
}
