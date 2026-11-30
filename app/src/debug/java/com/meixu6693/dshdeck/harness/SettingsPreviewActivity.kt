package com.meixu6693.dshdeck.harness

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.meixu6693.dshdeck.core.device.shell.BuiltinShellStatus
import com.meixu6693.dshdeck.settings.AccessibilityState
import com.meixu6693.dshdeck.settings.ProviderStore
import com.meixu6693.dshdeck.settings.SystemStatus
import com.meixu6693.dshdeck.ui.theme.DeckTheme

/**
 * Debug-only host for Compose UI tests.
 *
 * ActivityScenario (used by createComposeRule) is blocked by MIUI's background-activity gate
 * when the instrumentation process starts, so the test starts this activity through
 * UiAutomation (shell) instead and attaches with createEmptyComposeRule().
 */
class SettingsPreviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val status = SystemStatus(34, BuiltinShellStatus.Running, AccessibilityState.On, notificationsAllowed = true)
        setContent {
            DeckTheme {
                HarnessProductSettings(
                    store = ProviderStore.get(this),
                    status = status,
                    androidRelease = "14",
                    onFix = {},
                    onBack = { finish() },
                    onOpenModels = {},
                    onOpenScreens = {},
                    onOpenSkills = {},
                    onOpenAbout = {},
                    updateAvailable = false,
                    openPhoneOps = false,
                    onPhoneOpsOpened = {},
                    openUpdates = false,
                    autonomous = false,
                    onAutonomous = {},
                )
            }
        }
    }
}
