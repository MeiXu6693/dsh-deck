package com.meixu6693.dshdeck.webshell

import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.meixu6693.dshdeck.ui.theme.DeckTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PreviewEdgeHandleTest {
    @get:Rule val compose = createComposeRule()

    @Test fun tabHasOneSmallTargetAndOneRestoreAction() {
        var restores = 0
        compose.setContent {
            DeckTheme(dark = false, reduceMotion = true) {
                PreviewEdgeHandle(DeckTheme.colors.ok) { restores++ }
            }
        }
        compose.onNode(hasClickAction())
            .assertWidthIsEqualTo(18.dp)
            .assertHeightIsEqualTo(64.dp)
            .performClick()
        assertEquals(1, restores)
    }
}
