package com.meixu6693.dshdeck.core.cap.phone

import com.meixu6693.dshdeck.core.screen.uistate.ScreenFamily
import com.meixu6693.dshdeck.core.screen.uistate.tools.ScreenTool
import com.meixu6693.dshdeck.core.tool.AgentTool

/** 手机能力的 id,也是手机那一套工具名字的前缀。 */
const val PHONE = "phone"

/** 手机读屏的 snapshotId 以它开头(端口的随机编号与稳定编号都是),看编号就知道是手机的。 */
const val PHONE_SNAPSHOT_PREFIX = "p"

/** 手机读屏、控件引用和操作共用同一套快照编号。 */
internal val PHONE_FAMILY = ScreenFamily(PHONE, snapshotPrefix = PHONE_SNAPSHOT_PREFIX, sandboxCallable = true, ownPrompts = setOf("observe", "back", "scroll", "type_text", "clear_text"))

/** 手机专属的工具。 */
internal interface PhoneTool : AgentTool {
    override val capability: String get() = PHONE
    override val sandboxCallable: Boolean get() = true
}

internal object PhoneScreenTools {
    val all = ScreenTool.of(PHONE_FAMILY)
}
