package com.meixu6693.dshdeck.harness

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.meixu6693.dshdeck.ChineseUi
import java.io.FileInputStream
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The standalone settings home routes a search hit to its category and focuses the
 * matching row without executing it. The settings page is hosted by a debug-only
 * activity started through UiAutomation: MIUI blocks ActivityScenario's background
 * activity start when the instrumentation process starts, which used to hang the rule.
 */
@RunWith(AndroidJUnit4::class)
class HarnessProductSettingsUiTest {
    @get:Rule(order = Int.MIN_VALUE)
    val chinese = ChineseUi()

    @get:Rule
    val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun searchResultOpensItsCategoryAndFocusesTheRow() {
        assumeTrue("Requires the standalone Harness product", context.packageName.endsWith(".harness"))
        startPreviewActivity()
        compose.waitUntil(15_000) {
            compose.onAllNodesWithTag("harness-settings-search").fetchSemanticsNodes().isNotEmpty()
        }

        compose.onNodeWithTag("harness-settings-search").assertIsDisplayed().performTextInput("channel")
        compose.waitForIdle()
        compose.onNodeWithTag("setting-result-updates.channel").assertIsDisplayed().performClick()
        compose.waitForIdle()

        compose.onNodeWithTag("setting-updates.channel").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("setting-model.current").assertDoesNotExist()
    }

    private fun startPreviewActivity() {
        val component = "com.meixu6693.dshdeck.harness/com.meixu6693.dshdeck.harness.SettingsPreviewActivity"
        instrumentation.uiAutomation.executeShellCommand("am start -W -n $component").use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).bufferedReader().readText()
        }
    }
}
