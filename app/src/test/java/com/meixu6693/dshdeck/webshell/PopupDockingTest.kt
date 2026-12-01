package com.meixu6693.dshdeck.webshell

import com.meixu6693.dshdeck.capsule.CapsuleDock
import com.meixu6693.dshdeck.capsule.CapsuleDocking
import com.meixu6693.dshdeck.capsule.DockArea
import com.meixu6693.dshdeck.capsule.DockSide
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PopupDockingTest {
    // 1000x800 的屏幕,四周让出 20/30:停靠区 left=20、right=980、top=30、bottom=770。
    private val area = DockArea(width = 1000, left = 20, top = 30, right = 980, bottom = 770, edgeLeft = 0, edgeRight = 1000)

    private fun dock(x: Int, y: Int, vx: Float = 0f, vy: Float = 0f) =
        PopupDocking.snap(x, y, vx, vy, 100, 60, area)

    @Test
    fun snapsToTheNearestEdgeOnly() {
        assertEquals(DockSide.Left, dock(10, 40).side)
        assertEquals(DockSide.Right, dock(880, 40).side)
    }

    @Test
    fun heightIsKeptSoItCanRestInTheMiddle() {
        // 松手时在中间,就停在侧边中间,不掉到角上。
        assertEquals(0.5f, dock(10, 370).fraction, 0.001f)
        assertEquals(0.272f, dock(10, 215).fraction, 0.005f)
    }

    @Test
    fun heightIsClampedToTheEdge() {
        assertEquals(0f, dock(10, -200).fraction, 0.001f)
        assertEquals(1f, dock(10, 2000).fraction, 0.001f)
    }

    @Test
    fun tiesGoRight() {
        assertEquals(DockSide.Right, dock(450, 370).side)
    }

    @Test
    fun dockedPositionHugsTheEdge() {
        assertEquals(20, PopupDocking.dockX(CapsuleDock(DockSide.Left, 0.5f), area, 100))
        assertEquals(880, PopupDocking.dockX(CapsuleDock(DockSide.Right, 0.5f), area, 100))
        assertEquals(30, PopupDocking.dockY(CapsuleDock(DockSide.Left, 0f), area, 60))
        assertEquals(370, PopupDocking.dockY(CapsuleDock(DockSide.Left, 0.5f), area, 60))
        assertEquals(710, PopupDocking.dockY(CapsuleDock(DockSide.Left, 1f), area, 60))
    }

    @Test
    fun dragStaysInsideTheArea() {
        assertEquals(0, PopupDocking.dragX(-200, area, 100))
        assertEquals(900, PopupDocking.dragX(2000, area, 100))
        assertEquals(300, PopupDocking.dragX(300, area, 100))
        assertEquals(30, PopupDocking.dragY(-200, area, 60))
        assertEquals(710, PopupDocking.dragY(2000, area, 60))
    }

    @Test
    fun fractionMatchesCapsuleMath() {
        assertEquals(0f, CapsuleDocking.fraction(area.top, area, 60))
        assertEquals(1f, CapsuleDocking.fraction(area.bottom - 60, area, 60))
    }

    @Test
    fun flingProjectionMatchesThePipDeceleration() {
        // 每毫秒衰减 0.998:2000px/s 还能滑 998px,负速度方向相反。
        assertEquals(998f, PopupDocking.project(2000f), 0.5f)
        assertEquals(-998f, PopupDocking.project(-2000f), 0.5f)
        assertEquals(0f, PopupDocking.project(0f), 0.001f)
    }

    @Test
    fun flingCarriesTheWindowToTheOtherEdge() {
        // 贴着左边但向右甩得够快:落点在右半边,就贴右。
        assertEquals(DockSide.Right, dock(100, 370, vx = 3000f).side)
        assertEquals(DockSide.Left, dock(880, 370, vx = -3000f).side)
        // 轻轻一甩不动边。
        assertEquals(DockSide.Left, dock(100, 370, vx = 100f).side)
    }

    @Test
    fun flingAlsoCarriesTheHeight() {
        // 往下甩:落点更低,停得也更低。
        val up = dock(10, 100)
        val fling = dock(10, 100, vy = 1500f)
        assertTrue(fling.fraction > up.fraction)
        assertEquals(1f, dock(10, 100, vy = 5000f).fraction, 0.001f)
    }
}
