package com.meixu6693.dshdeck.core.agent

import com.meixu6693.dshdeck.core.model.ModelError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 主循环的各条策略:只看传进去的快照,返回决定。 */
class LoopPoliciesTest {
    @Test fun modelFailureReasons() {
        assertTrue("503" in StopRules.modelFailed(ModelError.Server(503)).reason)
        assertEquals("模型调用异常:boom", StopRules.modelFailed(IllegalStateException("boom")).reason)
        val task = StopRules.modelFailed(ModelError.TaskBudgetExceeded(5, 5)) as TaskState.Failed
        assertEquals(FailKind.TokenLimit, task.kind)
        assertTrue(task.reason.contains("5"))
        val daily = StopRules.modelFailed(ModelError.DailyBudgetExceeded("服务商甲", 10_000, 10_000)) as TaskState.Failed
        assertEquals(FailKind.TokenLimit, daily.kind)
        assertTrue(daily.reason.contains("服务商甲") && daily.reason.contains("本地日期"))
    }

    // ---- 重试 ----

    private val fixed = RetryPolicy(jitter = { 1.0 })

    @Test fun retriesOnlyTransientErrors() {
        assertEquals(1000L, fixed.delayFor(ModelError.Network(), 0))
        assertEquals(1000L, fixed.delayFor(ModelError.Server(503), 0))
        assertEquals(1000L, fixed.delayFor(ModelError.RateLimited(null), 0))
        assertEquals(1000L, fixed.delayFor(ModelError.StreamCut(), 0))
        assertEquals("stream_cut", RetryPolicy.label(ModelError.StreamCut()))
        for (e in listOf(ModelError.Server(400), ModelError.Server(404), ModelError.Auth(), ModelError.QuotaExceeded(),
            ModelError.ModelNotFound(), ModelError.ContentRefused(), ModelError.BadResponse(), ModelError.ContextTooLong(), IllegalStateException())) {
            assertNull("$e", fixed.delayFor(e, 0))
        }
    }

    @Test fun backoffDoublesUpToCapAndStopsAfterMaxRetries() {
        val p = RetryPolicy(maxRetries = 5, jitter = { 1.0 })
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L, 8000L), (0..4).map { p.delayFor(ModelError.Network(), it) })
        assertNull(p.delayFor(ModelError.Network(), 5))
    }

    @Test fun jitterKeepsHalfTheWait() {
        assertEquals(500L, RetryPolicy(jitter = { 0.0 }).delayFor(ModelError.Network(), 0))
        assertEquals(750L, RetryPolicy(jitter = { 0.5 }).delayFor(ModelError.Network(), 0))
    }

    @Test fun taskWaitBudgetStopsRetrying() {
        val p = RetryPolicy(jitter = { 1.0 }, taskWaitBudgetMs = 2500)
        assertEquals(1000L, p.delayFor(ModelError.Network(), 0, waitedInTaskMs = 1500))
        assertNull(p.delayFor(ModelError.Network(), 0, waitedInTaskMs = 1600))
        assertNull(p.delayFor(ModelError.RateLimited(5000), 0))
        assertNull(RetryPolicy.NONE.delayFor(ModelError.Server(503), 0))
    }

    @Test fun retryAfterIsHonouredAndCapped() {
        assertEquals(5000L, fixed.delayFor(ModelError.RateLimited(5000), 0))
        assertEquals(1_000L, fixed.delayFor(ModelError.RateLimited(0), 0))
        assertEquals(30_000L, fixed.delayFor(ModelError.RateLimited(600_000), 0))
        assertNull(fixed.delayFor(ModelError.RateLimited(5000), 3))
    }
}
