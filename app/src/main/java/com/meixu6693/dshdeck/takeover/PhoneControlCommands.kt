package com.meixu6693.dshdeck.takeover

import android.content.Context
import com.meixu6693.dshdeck.task.WebPhoneTurns

/**
 * 控制权命令门面：通知、副屏浮窗、插件卡片都只调这里。
 * 状态读取只有 [snapshotJson]（来自 PhoneControl），动作复用现有实现。
 */
object PhoneControlCommands {
    /** 只读快照（lease / runGate / handoff）。 */
    fun snapshotJson(): String = WebPhoneTurns.leaseSnapshot().toString()

    /** 强行接管：占用者下一次手机调用转等待。 */
    fun preempt(session: String): Boolean = WebPhoneTurns.takeoverForSession(session)

    /** 卡片「我来操作」：打开该次接管的预览，成功返回 true。 */
    fun openHandoff(app: Context, session: String, callId: String): Boolean =
        WebPhoneTurns.openHandoff(app, session, callId)

    /** 浮窗「完成」：交还控制权；失败时状态保持 handedOver，可再点一次重试。 */
    suspend fun returnHandoff(takeover: Takeover?, key: Int? = null): Boolean =
        takeover?.handBack(key) ?: false

    /** 交还失败后的重试：与 returnHandoff 同一个动作（幂等）。 */
    suspend fun retryHandoff(takeover: Takeover?, key: Int? = null): Boolean =
        returnHandoff(takeover, key)

    /** 「我自己做完了」：不再给 agent 操作，只核实结果。 */
    suspend fun skipHandoff(takeover: Takeover?, key: Int? = null): Boolean =
        takeover?.finishedMyself(key) ?: false
}