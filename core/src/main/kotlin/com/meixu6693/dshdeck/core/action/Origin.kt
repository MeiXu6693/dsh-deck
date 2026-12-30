package com.meixu6693.dshdeck.core.action

/** 子步画面怎么存:交给调用方(模型单步按自己的顺序存)、界面变了才当场存。 */
enum class Frames { Caller, WhenChanged }

/** 被拦下时的说明写给谁看:模型(中文说明、确认流程)、调用方自己按代码说明。 */
enum class RefusalStyle { Model, Code }

/**
 * 一种来源和别的来源有意不同的地方,只在这里写;执行顺序本身对所有来源都一样。
 * [source] 是运行记录里的 source。
 */
data class OriginPolicy(
    val source: String,
    /** 能用用户的同意放行付款;其余来源碰到付款就停,交还模型,从不假设用户同意过。 */
    val usesGrant: Boolean,
    /** 没配确认关卡时也判不可逆:子步命中就停,不靠关卡。 */
    val judgeWithoutGate: Boolean,
    /** 找不到点在哪个元素上:true 不执行;false 放行但留痕。 */
    val refuseUnresolved: Boolean,
    val frames: Frames,
    /** 被确认关卡拦下的这次调用本身就是交给模型的结果,照常记进运行记录。 */
    val recordsRefusal: Boolean,
    val refusals: RefusalStyle,
)

/** 一次动作从哪来;[step] 是它所在的循环轮次。 */
sealed interface Origin {
    val step: Int
    val policy: OriginPolicy

    /** 模型的一次工具调用。 */
    data class Model(override val step: Int) : Origin {
        override val policy get() = MODEL
    }

    /** 批量动作里的一步。 */
    data class Batch(override val step: Int) : Origin {
        override val policy get() = BATCH
    }

    companion object {
        // 只有模型单步能经用户同意放行付款;其余来源碰到付款就停下交还
        private val MODEL = OriginPolicy(
            "model", usesGrant = true, judgeWithoutGate = false, refuseUnresolved = false,
            frames = Frames.Caller,
            recordsRefusal = true, refusals = RefusalStyle.Model,
        )
        private val BATCH = OriginPolicy(
            "batch", usesGrant = false, judgeWithoutGate = true, refuseUnresolved = true,
            frames = Frames.WhenChanged,
            recordsRefusal = false, refusals = RefusalStyle.Code,
        )
    }
}
