package com.meixu6693.dshdeck.webshell

import com.meixu6693.dshdeck.capsule.CapsuleDock
import com.meixu6693.dshdeck.capsule.CapsuleDocking
import com.meixu6693.dshdeck.capsule.DockArea
import com.meixu6693.dshdeck.capsule.DockSide
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 小窗停靠:只按水平中线决定贴左还是贴右,竖直位置留着不动,所以能停在侧边正中。
 * 松手时先按速度算出「甩到哪儿」,再按那个落点决定贴哪边——和薄荷小窗同一套惯性([project])。
 */
object PopupDocking {
    // The raw finger travel matters even after the window hits the physical edge.
    internal fun atEdge(dock: CapsuleDock, area: DockArea, width: Int, startX: Int): Boolean =
        abs(startX - dockX(dock, area, width)) <= 1

    internal fun pushOut(side: DockSide, dx: Float, dy: Float, density: Float): Boolean {
        val outward = if (side == DockSide.Left) -dx else dx
        return outward.isFinite() && outward >= 24f * density && outward >= abs(dy) * 1.5f
    }

    /** Keep the tab centred on the preview. The tab never changes the saved dock fraction. */
    internal fun tabPosition(dock: CapsuleDock, area: DockArea, previewHeight: Int, tab: PopupSize): Pair<Int, Int> {
        val x = if (dock.side == DockSide.Left) area.edgeLeft else area.edgeRight - tab.width
        val y = dockY(dock, area, previewHeight) + (previewHeight - tab.height) / 2
        return x.coerceAtLeast(area.edgeLeft) to CapsuleDocking.fitY(y, area, tab.height)
    }

    /** 每毫秒速度衰减到 0.998,与薄荷小窗的物理参数一致。 */
    private const val DECELERATION = 0.998f

    /** 以 [velocity](像素/秒)甩出后还能滑多远。 */
    fun project(velocity: Float): Float = (velocity / 1000f) * DECELERATION / (1f - DECELERATION)

    /** 松手:[x]/[y] 是窗口左上角,[vx]/[vy] 是松手时的速度(像素/秒)。 */
    fun snap(x: Int, y: Int, vx: Float, vy: Float, width: Int, height: Int, area: DockArea): CapsuleDock {
        val landX = x + project(vx)
        val landY = y + project(vy)
        val side = if (landX + width / 2f < area.width / 2f) DockSide.Left else DockSide.Right
        val fraction = CapsuleDocking.fraction(landY.roundToInt(), area, height)
        return CapsuleDock(side, if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f)
    }

    /** 原地松手(没有速度)。 */
    fun snap(x: Int, y: Int, width: Int, height: Int, area: DockArea): CapsuleDock =
        snap(x, y, 0f, 0f, width, height, area)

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
