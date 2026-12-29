package com.meixu6693.dshdeck.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.meixu6693.dshdeck.ChineseUi
import com.meixu6693.dshdeck.cap.web.KeptPage
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import com.meixu6693.dshdeck.chat.ui.KeptLine

@RunWith(AndroidJUnit4::class)
class KeptPageUiTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()

    @get:Rule val compose = createComposeRule()

    private val page = KeptPage(1, "c1", "r1", "把这门课点开,从第 3 节开始播,挂着别关", "course.example.com", null, "第 3 节",
        System.currentTimeMillis(), System.currentTimeMillis() + 2 * 3_600_000L - 30_000)
    @Test fun chatRowShowsHostTimeAndCloses() {
        var closed = 0
        compose.setContent { DeckTheme(dark = false, reduceMotion = true) { KeptLine(page) { closed++ } } }
        compose.onNodeWithText("这一页保持在后台运行").assertIsDisplayed()
        compose.onNodeWithText("course.example.com · 2 小时后自动关").assertIsDisplayed()
        compose.onNodeWithTag("kept-close").performClick()
        assertEquals(1, closed)
    }
}
