package com.meixu6693.dshdeck.settings

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeatureFlagsPreviewAutoHideTest {
    @Test fun unsetPreferenceClosesPreviewByDefault() = runBlocking {
        val flags = FeatureFlags(FeatureFlagsCapsuleTest.MemoryPrefs())
        assertTrue(flags.previewAutoHide())
        assertTrue(flags.previewAutoHideChanges().first())
    }

    @Test fun explicitChoiceSurvivesReopeningSettings() = runBlocking {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        FeatureFlags(prefs).setPreviewAutoHide(false)
        val reopened = FeatureFlags(prefs)
        assertFalse(reopened.previewAutoHide())
        assertFalse(reopened.previewAutoHideChanges().first())
        reopened.setPreviewAutoHide(true)
        assertTrue(FeatureFlags(prefs).previewAutoHideChanges().first())
    }
}
