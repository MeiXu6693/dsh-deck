package com.meixu6693.dshdeck.core.harness

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 用户正在自己操作手机时,agent 发起的手机调用先挂起,等人交还控制权再回一句「手机正在被使用」。
 *
 * 这一层完全不提界面:对 agent 来说只有「现在手机被人占着」,没有任何浮层概念。
 * [begin]/[end] 成对出现(可嵌套),释放计数归零才算交还;[awaitRelease] 只问一件事——
 * 这次调用进来时有没有人在接管。超过 [WAIT_MS] 也按接管算,免得 HTTP 线程被无限期占住。
 */
object UserTakeover {
    /** 调用最多挂起多久;到点仍在使用中就让 agent 重新观察,不把连接吊死。 */
    const val WAIT_MS = 120_000L

    @Volatile var generation = 0L
        private set

    private val depth = AtomicInteger(0)
    private val _active = MutableStateFlow(false)

    /** 此刻是否有人在接管(弹窗画接管态、测试断言用)。 */
    val active: StateFlow<Boolean> = _active.asStateFlow()

    @Synchronized fun begin() {
        generation++
        depth.incrementAndGet()
        _active.value = true
    }

    @Synchronized fun end() {
        if (depth.updateAndGet { current -> if (current > 0) current - 1 else 0 } == 0) _active.value = false
    }

    fun isActive(): Boolean = _active.value

    /**
     * 进来时没人在接管就立刻返回 false(不等待);有人在接管就等到交还或 [timeoutMs] 到点,
     * 两种都返回 true,调用方据此让 agent 重新 observe。
     */
    suspend fun awaitRelease(timeoutMs: Long = WAIT_MS): Boolean {
        if (!_active.value) return false
        withTimeoutOrNull(timeoutMs) { _active.first { !it } }
        return true
    }
}
