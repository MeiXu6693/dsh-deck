package com.meixu6693.dshdeck.webshell

import com.meixu6693.dshdeck.capsule.CapsuleDock
import com.meixu6693.dshdeck.capsule.CapsuleDocking
import com.meixu6693.dshdeck.capsule.DockArea
import com.meixu6693.dshdeck.capsule.DockSide
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test fun onlyANewGestureFromTheRestingEdgeCanTuck() {
        for (side in DockSide.entries) {
            val dock = CapsuleDock(side, 0.5f)
            val start = PopupDocking.dockX(dock, area, 100)
            val outward = if (side == DockSide.Right) 1 else -1
            assertTrue(PopupDocking.atEdge(dock, area, 100, start))
            assertFalse(PopupDocking.atEdge(dock, area, 100, 450))
            assertFalse(PopupDocking.atEdge(dock, area, 100, start - outward * 12))
            assertFalse(PopupDocking.atEdge(dock, area, 100, start + outward * 20))
            assertFalse(PopupDocking.pushOut(side, -outward * 600f, 0f, 1f))
            assertTrue(PopupDocking.pushOut(side, outward * 24f, 0f, 1f))
        }
    }

    @Test fun aVerticalDragOrAnAccidentalNudgeDoesNotTuck() {
        for (density in listOf(1f, 1.5f, 2.75f, 4f)) {
            for (side in DockSide.entries) {
                val outward = if (side == DockSide.Right) density else -density
                assertFalse(PopupDocking.pushOut(side, 23f * outward, 0f, density))
                assertTrue(PopupDocking.pushOut(side, 24f * outward, 5f * density, density))
                assertFalse(PopupDocking.pushOut(side, 25f * outward, -22f * density, density))
                assertFalse(PopupDocking.pushOut(side, 50f * outward, 140f * density, density))
                assertFalse(PopupDocking.pushOut(side, Float.NaN, 0f, density))
            }
        }
    }

    @Test fun tabFollowsThePreviewCentreAndRespectsInsets() {
        val safe = area.copy(left = 62, right = 968, edgeLeft = 42, edgeRight = 988)
        val tab = PopupSize(18, 64)
        for (side in DockSide.entries) for (fraction in listOf(0f, 0.5f, 1f)) {
            val saved = CapsuleDock(side, fraction)
            val normal = PopupDocking.dockY(saved, safe, 200)
            val (x, y) = PopupDocking.tabPosition(saved, safe, 200, tab)
            assertEquals(if (side == DockSide.Left) 42 else 970, x)
            assertEquals(normal + 100, y + tab.height / 2)
        }
    }

    @Test fun tabRemainsReachableForVeryWideAndVeryTallFrames() {
        val tab = PopupSize(18, 64)
        for (height in listOf(15, 56, 1100, 2000)) {
            for (fraction in listOf(0f, 0.5f, 1f)) {
                val (_, y) = PopupDocking.tabPosition(CapsuleDock(DockSide.Right, fraction), area, height, tab)
                assertTrue(y >= area.top && y + tab.height <= area.bottom)
            }
        }
    }
}
