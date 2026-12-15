package com.meixu6693.dshdeck.harness

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 手机操作授权：由 MCP 自己弹窗并阻塞这次工具调用。
 *
 * 设计要点：agent 看不到授权窗口，也不需要重试——未授权时工具调用就停在这里，
 * 用户点「允许」后同一次调用继续执行；点「拒绝」则这次调用返回被拒绝。
 */
object PhoneApprovalPrompt {
    /** Once=只放行这一次调用（不写授权）；Session=本次会话都允许；Deny=拒绝。 */
    enum class Decision { Once, Session, Deny }

    class Ask(
        val title: String,
        val detail: String,
        val rememberable: Boolean,
        /** 发起这次请求的 DSH 会话；卡片只在这个会话里显示。 */
        val session: String,
        val answer: CompletableDeferred<Decision> = CompletableDeferred(),
    )

    private val _current = MutableStateFlow<Ask?>(null)
    val current: StateFlow<Ask?> = _current.asStateFlow()

    /** 弹窗并等待用户选择；5 分钟没有回应按拒绝处理，避免工具调用永远挂着。 */
    suspend fun ask(title: String, detail: String, rememberable: Boolean, session: String): Decision {
        val ask = Ask(title, detail, rememberable, session)
        _current.value = ask
        val started = System.currentTimeMillis()
        DeckLog.phone("approval shown rememberable=" + rememberable + " session=" + session + " title=" + title)
        return try {
            // 授权没有固定时限：MCP 调用的超时已经放宽到 17 分钟，
            // 这里等满 15 分钟，用户不点才按拒绝返回。
            val decision = withTimeoutOrNull(15 * 60_000L) { ask.answer.await() }
            DeckLog.phone(
                "approval " + (if (decision == null) "timeout" else decision.name) +
                    " after=" + (System.currentTimeMillis() - started) + "ms session=" + session,
            )
            decision ?: Decision.Deny
        } finally {
            if (_current.value === ask) _current.value = null
        }
    }

    fun answer(decision: Decision) {
        val ask = _current.value ?: return
        DeckLog.phone("approval answered " + decision.name + " session=" + ask.session + " rememberable=" + ask.rememberable)
        _current.value = null
        ask.answer.complete(decision)
    }
}