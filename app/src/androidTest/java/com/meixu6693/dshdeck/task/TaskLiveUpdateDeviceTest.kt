package com.meixu6693.dshdeck.task

import com.meixu6693.dshdeck.core.safety.gate.ConfirmationRequest
import com.meixu6693.dshdeck.core.safety.gate.IrrevAction

import android.app.Notification
import android.app.NotificationManager
import android.os.SystemClock
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.meixu6693.dshdeck.DeviceTaskState
import com.meixu6693.dshdeck.R
import com.meixu6693.dshdeck.cap.phone.a11y.DeviceSupport.pollUntil
import com.meixu6693.dshdeck.chat.ConversationStore
import com.meixu6693.dshdeck.core.agent.TaskState
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 36)
class TaskLiveUpdateDeviceTest {
    @get:Rule val foreground = ActivityScenarioRule(ComponentActivity::class.java)

    @Test fun sameNotificationFollowsTheTaskAndDisappearsWhenItEnds() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val nm = context.getSystemService(NotificationManager::class.java)
        val thread = UUID.randomUUID().toString()
        val goal = "先在铁路12306查余票，再去携程看酒店，最后去小红书找攻略，先问我哪天出发。"
        val agent = ScriptedAgent()
        val target = TaskService.openApp(context, thread)
        // Optional time for an observer to inspect the OEM status bar outside Deck.
        val observeMs = InstrumentationRegistry.getArguments().getString("observeChipMs")?.toLongOrNull()?.coerceIn(0, 30_000) ?: 0
        fun progress() = nm.activeNotifications.firstOrNull {
            it.notification.channelId == TaskService.CHANNEL_PROGRESS && it.notification.contentIntent == target
        }
        fun awaitLabel(text: String) = requireNotNull(pollUntil(15_000) {
            progress()?.takeIf { it.notification.shortCriticalText == text }
        }) { "Missing task notification with label " + text }.also {
            assertTrue(it.notification.hasPromotableCharacteristics())
            assertTrue(it.notification.extras.getBoolean("android.requestPromotedOngoing"))
            Log.i("DeckLiveUpdateTest", "label=${it.notification.shortCriticalText} eligible=${it.notification.hasPromotableCharacteristics()} allowed=${nm.canPostPromotedNotifications()} promoted=${it.notification.flags and Notification.FLAG_PROMOTED_ONGOING != 0}")
            if (observeMs > 0) SystemClock.sleep(observeMs)
        }
        val env = testTasks
        val previous = env.evalHooks.agent
        check(!DeviceTaskState.busy.value)
        try {
            env.evalHooks.agent = { _, _ -> agent }
            TaskService.start(context, goal, thread)
            agent.awaitCall()
            val preparing = context.getString(R.string.runtime_preparing)
            val running = awaitLabel(preparing)
            agent.step { turn ->
                turn.preview("正在检查行程")
                "preview"
            }
            assertEquals("preview", agent.awaitCall().result)
            assertEquals(running.key, awaitLabel(preparing).key)
            agent.step { turn ->
                turn.approve(ConfirmationRequest(IrrevAction.submit, "行程", "仅测试确认通知", null, context.packageName)).toString()
            }
            assertEquals(running.key, awaitLabel(context.getString(R.string.chat_wait_approval)).key)
            val run = DeviceTaskState.runs.value.single { it.conversationId == thread }
            val waiting = run.state.value as TaskState.WaitingConfirmation
            TaskService.decline(context, ConfirmationNotifier.requestKey(waiting), run.key)
            assertEquals("false", agent.awaitCall().result)
            agent.answer("周五。")
            val cleared = pollUntil(15_000) { true.takeIf { !DeviceTaskState.busy.value && progress() == null } }
            assertNotNull("state=${DeviceTaskState.state.value.javaClass.simpleName}, busy=${DeviceTaskState.busy.value}, remaining=${progress()?.id}", cleared)
            assertEquals("周五。", (DeviceTaskState.state.value as TaskState.Succeeded).answer)
        } finally {
            DeviceTaskState.runs.value.firstOrNull { it.conversationId == thread }?.let {
                TaskService.cancel(context, it.key)
                pollUntil(10_000) { true.takeIf { !DeviceTaskState.busy.value } }
            }
            env.evalHooks.agent = previous
            ConversationStore.shared(context).delete(thread)
            nm.activeNotifications.filter { it.notification.contentIntent == target }.forEach { nm.cancel(it.tag, it.id) }
        }
    }
}
