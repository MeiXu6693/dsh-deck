package com.meixu6693.dshdeck.webshell

import com.meixu6693.dshdeck.capsule.CapsuleDock
import com.meixu6693.dshdeck.capsule.CapsuleDocking
import com.meixu6693.dshdeck.capsule.DockArea
import com.meixu6693.dshdeck.capsule.DockSide

/**
 * 小窗停靠:水平按中线分左右、竖直按中线分上下,合成最近的那个屏幕角。
 * 摆位、拖动、夹取全部借胶囊自己的纯函数([CapsuleDocking]),这里只把「贴边」换成「贴角」。
 */
object PopupDocking {
    /** 松手:[x]/[y] 是窗口左上角,[area] 是此刻能摆的范围;返回要贴的角。 */
    fun snap(x: Int, y: Int, width: Int, height: Int, area: DockArea): CapsuleDock {
        val side = if (x + width / 2 < area.width / 2) DockSide.Left else DockSide.Right
        val fraction = if (CapsuleDocking.fraction(y, area, height) < 0.5f) 0f else 1f
        return CapsuleDock(side, fraction)
    }

    /** 停靠在 [dock] 时窗口的左边。 */
    fun dockX(dock: CapsuleDock, area: DockArea, width: Int): Int = CapsuleDocking.dockedX(dock.side, area, width)

    /** 停靠在 [dock] 时窗口的上边(放不下时往上夹)。 */
    fun dockY(dock: CapsuleDock, area: DockArea, height: Int): Int =
        CapsuleDocking.fitY(CapsuleDocking.y(dock.fraction, area, height), area, height)

    /** 拖动中窗口的左边:最多让看得见的小窗贴到屏幕边。 */
    fun dragX(x: Int, area: DockArea, width: Int): Int = CapsuleDocking.dragX(x, area, width)

    /** 拖动中窗口的上边:不出可摆范围。 */
    fun dragY(y: Int, area: DockArea, height: Int): Int = CapsuleDocking.fitY(y, area, height)
}
