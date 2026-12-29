package com.meixu6693.dshdeck.core.tool

import com.meixu6693.dshdeck.core.safety.gate.ConfirmationRequest
import com.meixu6693.dshdeck.core.screen.vision.ImageOps
import com.meixu6693.dshdeck.core.screen.vision.VisionService
import com.meixu6693.dshdeck.core.screen.visual.Shots
import com.meixu6693.dshdeck.core.capability.CapabilityKey
import com.meixu6693.dshdeck.core.run.RunSpec

/** 本任务的工具配置。各能力自行管理端口。 */
internal class ToolConfig(
    val visionEnabled: Boolean,
    val recordFrames: Boolean,
    val vision: VisionService?,
    val inlineScreen: Boolean,
    /** 元素优先:可读页面不把截图送给主模型,读不到时自动补图。 */
    val adaptiveVision: Boolean,
    val imageOps: ImageOps?,
    val runSpec: RunSpec? = null,
    /** 这个对话里用户发来的屏幕;没有时不提供 view_user_screen。 */
    val userScreens: com.meixu6693.dshdeck.core.screen.user.UserScreenSource? = null,
    /** 存下的运行记录;给了、而这个对话之前有记过运行的轮次时提供 history_read。 */
    val runRecords: com.meixu6693.dshdeck.core.run.record.RunRecords? = null,
    /** Save a captured PNG in this task's workspace; screen tools do not depend on the sandbox capability. */
    val saveScreenshot: (suspend (String, ByteArray) -> String)? = null,
)

/**
 * 工具执行时共用的东西:配置、核查材料、能力放进来的东西([get]),以及跨工具的少量状态(被拒的付款申报、允许打开的链接……)。
 * 工具本身无状态,都从这里取。有界面的能力的读屏状态也是放进来的一份,由界面状态一侧取用。
 */
internal class ToolContext(
    val config: ToolConfig,
    val evidence: EvidenceLog,
    /** 本任务可能提供的全部工具的声明(页面脚本按动作找工具)。 */
    val tools: ToolIndex,
    val shots: Shots,
) {
    private val parts = HashMap<CapabilityKey<*>, Any>()

    /** 能力在任务开始时放进来的东西;没放为 null。 */
    @Suppress("UNCHECKED_CAST")
    operator fun <T : Any> get(key: CapabilityKey<T>): T? = parts[key] as T?

    operator fun <T : Any> set(key: CapabilityKey<T>, value: T) { parts[key] = value }

    /** 最近一次被拒的付款申报;接管付款时补上模型没写的商品和金额。 */
    var refusedPay: ConfirmationRequest? = null
    /** 本次任务有没有成功打开过 App;没有时核查器知道没有屏幕可对照。 */
    var appOpened = false
    /** 本次调用的编号;页面脚本里的动作按它编号。 */
    var callId = ""
    /** 自己不动界面的工具(页面脚本)里的动作经它回到执行入口;只读调用、测试里不给时里面的动作一律不做。 */
    var sub: SubActions? = null
    /** 本次调用所在的轮次(循环的「第 N 步」)。 */
    var currentStep: Int
        get() = shots.step
        set(v) { shots.step = v }

    /** 这次调用的工具会由分发器报实际效果(effect):「没变化」由效果来说,这里不另提示。 */
    var reportsEffect = false

    /** 这次调用里能力为节奏有意停下的时间(见 [ToolExecution.waitMs]);能力在停下时往上加,分发器每次调用清零后交进结果。 */
    var pacedWaitMs = 0L

    /** 这次调用里停留时轻轻滚了几下页面(见 [com.meixu6693.dshdeck.core.screen.uistate.IdleScroll]);和 [pacedWaitMs] 一样每次调用清零,只进运行记录。 */
    var idleScrolls = 0
}

/** 模型写的申报字段截短到界面原样显示得下。 */
internal fun capField(s: String): String = s.trim().let { if (it.length <= CONFIRM_FIELD_MAX) it else it.take(CONFIRM_FIELD_MAX - 1) + "…" }
