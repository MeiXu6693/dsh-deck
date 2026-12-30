package com.meixu6693.dshdeck.capsule

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CapsuleEdgeContentTest {
    @get:Rule val compose = createComposeRule()

    @Test fun leftHalfIsNarrowAndTapRestores() = check(DockSide.Left)
    @Test fun rightHalfIsNarrowAndTapRestores() = check(DockSide.Right)

    @Test fun runningHalfRetainsTheStatusRing() {
        compose.setContent {
            DeckTheme(dark = false, reduceMotion = true) {
                CapsuleEdgeContent(DockSide.Left, 0.4f, CapsuleView.Shown(CapsuleKind.Running, "Demo")) {}
            }
        }
        compose.onNodeWithTag("capsule-ring", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithTag("capsule-edge").assertWidthIsEqualTo(20.dp)
    }

    private fun check(side: DockSide) {
        var restored = 0
        compose.setContent { DeckTheme { CapsuleEdgeContent(side, 0.4f) { restored++ } } }
        val half = compose.onNodeWithTag("capsule-edge")
        half.assertWidthIsEqualTo(20.dp)
        val size = half.fetchSemanticsNode().size
        assertTrue("half-circle window must be narrower than the ball: " + size, size.width < size.height)
        half.performClick()
        assertEquals(1, restored)
    }
}
