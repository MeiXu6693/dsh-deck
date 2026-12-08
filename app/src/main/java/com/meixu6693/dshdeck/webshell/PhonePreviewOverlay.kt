package com.meixu6693.dshdeck.webshell

import android.content.Context
import android.graphics.Bitmap
import com.meixu6693.dshdeck.cap.phone.display.PipInput

/**
 * 手机预览浮层的对外入口。窗口实现已经换成无障碍浮层(见 [PhonePreviewPopup]),名字保持不变:
 * [com.meixu6693.dshdeck.DeckApp] 和 WebShell 的调试桥都按这个名字调。
 */
object PhonePreviewOverlay {
    /** 整屏预览页顶掉浮窗时置上,不再画。 */
    var suppressed: Boolean
        get() = PhonePreviewPopup.suppressed
        set(value) { PhonePreviewPopup.suppressed = value }

    fun show(context: Context, bitmap: Bitmap, needsYou: Boolean, done: Boolean, pipInput: PipInput?) =
        PhonePreviewPopup.show(context, bitmap, needsYou, done, pipInput)

    fun hide() = PhonePreviewPopup.hide()

    /**
     * Web 卡片按「会话 + 调用 ID」打开指定接管预览：等价于用户在主屏点「我来操作」。
     * 找不到仍在等待的调用时返回 false，由调用方提示「这次任务已经结束」。
     */
    fun openHandoff(context: Context, sessionId: String, callId: String): Boolean =
        com.meixu6693.dshdeck.task.WebPhoneTurns.openHandoff(context, sessionId, callId)

    /** agent 观察/截屏前把浮层藏起来,做完再放回。 */
    suspend fun <T> hiddenWhile(block: suspend () -> T): T = PhonePreviewPopup.hiddenWhile(block)
}
