package com.meixu6693.dshdeck.task

import com.meixu6693.dshdeck.capsule.CapsuleCards
import com.meixu6693.dshdeck.capsule.CapsuleKind
import com.meixu6693.dshdeck.capsule.CapsuleRun
import com.meixu6693.dshdeck.capsule.CardContent
import com.meixu6693.dshdeck.capsule.CardRun
import com.meixu6693.dshdeck.core.agent.GateReason
import com.meixu6693.dshdeck.core.agent.TaskState
import com.meixu6693.dshdeck.i18n.ChineseTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test

/** 排在开始队列里、还没开始的任务:各处都写排队中,不写已暂停,也不给「继续」(点了也开始不了)。 */
class QueuedStateTest {
    @get:Rule val texts = ChineseTexts()

    private val why = "排队中:前面还有 1 个任务"
    private val queued = TaskState.Held(GateReason.queued(why))

    @Test fun queuedIsNotResumable() {
        assertFalse(queued.reason.resumable)
        assertFalse(queued.reason.needsYou)
    }

    @Test fun capsuleOffersContinueOnlyWhenResumable() {
        fun held(reason: GateReason) = CapsuleCards.content(
            CardRun(CapsuleRun("a", "c-a", TaskState.Held(reason)), CapsuleKind.Held, ""),
        )
        assertEquals(CardContent.Held("挪走了", true), held(TaskGate.paused("挪走了")))
        assertEquals(CardContent.Held("选一下", false), held(TaskGate.userStep("选一下")))
        assertEquals(CardContent.Held("先打开无障碍", true), held(GateReason("x", "先打开无障碍", resumable = true, needsYou = true)))
    }

    @Test fun notificationSaysQueued() {
        assertEquals("排队中" to why, TaskService.describe(queued))
        assertEquals("已暂停" to "挪走了", TaskService.describe(TaskState.Held(TaskGate.paused("挪走了"))))
    }

    @Test fun capsuleCardHasNoContinue() {
        assertEquals(CardContent.Held(why, false), CapsuleCards.content(CardRun(CapsuleRun("a", "c-a", queued, goal = "订会议室"), CapsuleKind.Held, "")))
    }
}
