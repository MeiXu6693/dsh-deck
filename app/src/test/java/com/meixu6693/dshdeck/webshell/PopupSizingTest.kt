package com.meixu6693.dshdeck.webshell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PopupSizingTest {
    @Test
    fun smallKeepsFrameRatio() {
        val size = PopupSizing.small(360, 640, density = 2f)
        assertEquals(192, size.width)
        assertEquals(341, size.height)
    }

    @Test
    fun expandedUsesEightyFivePercentOnWideScreen() {
        // 2560x1600 平板上放 16:10 的画面:85% 宽直接放得下。
        val size = PopupSizing.expanded(2560, 1600, 2560, 1600, density = 2f)
        assertEquals(2176, size.width)
        assertEquals(1360, size.height)
    }

    @Test
    fun expandedShrinksWhenTallerThanScreen() {
        // 竖画面放到横屏平板上:按可用高度反算宽度,不会越界。
        val size = PopupSizing.expanded(360, 640, 2560, 1600, density = 2f)
        assertEquals(1536, size.height)
        assertEquals(864, size.width)
    }

    @Test
    fun expandedRespectsSystemInsets() {
        val size = PopupSizing.expanded(360, 640, 2560, 1600, density = 2f, insetTop = 100, insetBottom = 60)
        assertEquals(1376, size.height)
        assertEquals(774, size.width)
    }

    @Test
    fun degenerateFramesStayPositive() {
        val small = PopupSizing.small(0, 0, density = 1f)
        assertTrue(small.width > 0 && small.height > 0)
        val expanded = PopupSizing.expanded(0, 0, 1080, 2400, density = 3f)
        assertTrue(expanded.width > 0 && expanded.height > 0)
    }
}
