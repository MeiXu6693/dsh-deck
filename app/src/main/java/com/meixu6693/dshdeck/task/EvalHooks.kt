package com.meixu6693.dshdeck.task

import com.meixu6693.dshdeck.chat.SharedFile
import com.meixu6693.dshdeck.core.agent.ExternalAgent

import com.meixu6693.dshdeck.core.agent.TaskState
import com.meixu6693.dshdeck.core.safety.gate.ConfirmationRequest
import com.meixu6693.dshdeck.core.cap.phone.OperatingPace

/**
 * 评测跑器用的钩子。只在测试里设置;产品代码里全是默认值,行为不变。
 */
class EvalHooks {
    /** androidTest supplies the DSH client. TaskRun still applies the normal phone authorization. */
    @Volatile internal var agent: ((String, (SharedFile) -> Unit) -> ExternalAgent)? = null

    /** 遇到接管时评测跑器怎么做:cancel(取消任务,记为 takeover)或 wait(等人处理)。由跑器读取。 */
    @Volatile var onTakeover: String = "cancel"

    /** 单题步数上限;null 用 Agent 的默认值。 */
    @Volatile var maxSteps: Int? = null

    /**
     * 确认关卡的自动回答;非空时不等用户,直接用它的结果(评测里恒为 false:绝不真的发送、删除、下单)。
     * 关卡照常记事件,卡片内容留给评测核对。
     */
    @Volatile var autoDecideConfirmation: ((ConfirmationRequest) -> Boolean)? = null

    /** 覆盖设置里的操作节奏;null 用设置里的。评测和真机验收默认用「快」,按参数才换成别的。 */
    @Volatile var operatingPace: OperatingPace? = null

    fun reset() {
        agent = null
        operatingPace = null
        onTakeover = "cancel"
        maxSteps = null
        autoDecideConfirmation = null
    }

    internal fun decisionFor(state: TaskState): Boolean? {
        val s = state as? TaskState.WaitingConfirmation ?: return null
        return autoDecideConfirmation?.invoke(s.request)
    }
}
