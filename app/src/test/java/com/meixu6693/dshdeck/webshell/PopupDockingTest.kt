package com.meixu6693.dshdeck.webshell

import com.meixu6693.dshdeck.capsule.CapsuleDocking
import com.meixu6693.dshdeck.capsule.DockArea
import com.meixu6693.dshdeck.capsule.DockSide
import org.junit.Assert.assertEquals
import org.junit.Test

class PopupDockingTest {
    // 1000x800 的屏幕,四周让出 20/30:停靠区 left=20、right=980、top=30、bottom=770。
    private val area = DockArea(width = 1000, left = 20, top = 30, right = 980, bottom = 770, edgeLeft = 0, edgeRight = 1000)

    @Test
    fun snapsToNearestCorner() {
        assertEquals(DockSide.Left to 0f, PopupDocking.snap(10, 40, 100, 60, area).let { it.side to it.fraction })
        assertEquals(DockSide.Right to 0f, PopupDocking.snap(880, 40, 100, 60, area).let { it.side to it.fraction })
        assertEquals(DockSide.Left to 1f, PopupDocking.snap(10, 690, 100, 60, area).let { it.side to it.fraction })
        assertEquals(DockSide.Right to 1f, PopupDocking.snap(880, 690, 100, 60, area).let { it.side to it.fraction })
    }

    @Test
    fun tiesGoRightAndBottomLikeTheCapsule() {
        // 竖:正好在中间按胶囊的 < 判定归下;横:中线并列归右。
        val dock = PopupDocking.snap(450, 370, 100, 60, area)
        assertEquals(DockSide.Right, dock.side)
        assertEquals(1f, dock.fraction)
    }

    @Test
    fun dockedPositionHugsTheCorner() {
        assertEquals(20, PopupDocking.dockX(com.meixu6693.dshdeck.capsule.CapsuleDock(DockSide.Left, 0f), area, 100))
        assertEquals(880, PopupDocking.dockX(com.meixu6693.dshdeck.capsule.CapsuleDock(DockSide.Right, 0f), area, 100))
        assertEquals(30, PopupDocking.dockY(com.meixu6693.dshdeck.capsule.CapsuleDock(DockSide.Left, 0f), area, 60))
        assertEquals(710, PopupDocking.dockY(com.meixu6693.dshdeck.capsule.CapsuleDock(DockSide.Left, 1f), area, 60))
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
}
