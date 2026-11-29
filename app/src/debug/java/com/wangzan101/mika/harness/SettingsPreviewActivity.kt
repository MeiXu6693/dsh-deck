package com.wangzan101.mika.harness

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.wangzan101.mika.core.device.shell.BuiltinShellStatus
import com.wangzan101.mika.settings.AccessibilityState
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.SystemStatus
import com.wangzan101.mika.ui.theme.MikaTheme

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
            MikaTheme {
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
