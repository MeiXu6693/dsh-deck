package com.meixu6693.dshdeck.core.agent

import com.meixu6693.dshdeck.core.model.Part
import com.meixu6693.dshdeck.core.run.record.RunEvent
import com.meixu6693.dshdeck.core.run.record.RunSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OutcomeJudgeTest {
    @Test fun recordedAsEventAndSummary() {
        val e = RunEvent.OutcomeJudged(5, RunOutcome.Partial.wire, "第三条没看", null)
        val back = RunEvent.decode(RunEvent.encode(e))
        assertEquals(e, back)
        assertTrue(RunEvent.encode(e).contains("\"type\":\"outcome\""))
        assertEquals(RunOutcome.Partial, RunOutcome.recorded(listOf(back)))
        assertNull(RunOutcome.recorded(listOf(RunEvent.TaskEnded(1, "succeeded", "ok"))))
        assertEquals("partial", RunSummary("r", "g", startedAtMs = 0).with(back).judged)
    }

    @Test fun laterTurnsSeeJudgedOutcome() {
        val text = (Conversation.context(listOf(
            Turn("前三条热搜的发布者", "只看了两条", "succeeded", result = "partial"),
            Turn("视频标题", "视频不存在", "succeeded", result = "not_possible"),
            Turn("有没有小王", "没有", "succeeded", result = "done"),
        ))!!.parts.single() as Part.Text).text
        assertTrue(text, text.contains("only partly done: 只看了两条") && text.contains("not done: 视频不存在") && text.contains("result: 没有"))
    }
}
