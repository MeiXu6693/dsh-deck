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

    /** agent 观察/截屏前把浮层藏起来,做完再放回。 */
    suspend fun <T> hiddenWhile(block: suspend () -> T): T = PhonePreviewPopup.hiddenWhile(block)
}
