package com.meixu6693.dshdeck.settings

import com.meixu6693.dshdeck.core.agent.SpeedFlags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FeatureFlagsSpeedTest {
    @Test fun defaultsDoNotWritePreferences() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        val flags = FeatureFlags(prefs)
        repeat(2) {
            assertEquals(SpeedFlags(inlineScreen = true, adaptiveVision = true), flags.speedFlags())
        }
        assertTrue(prefs.all.isEmpty())
    }

    @Test fun explicitOverridesSurviveReopening() {
        val prefs = FeatureFlagsCapsuleTest.MemoryPrefs()
        for (options in listOf(SpeedFlags.OFF, SpeedFlags(parallelTasks = true))) {
            FeatureFlags(prefs).setSpeed(options)
            assertEquals(options, FeatureFlags(prefs).speedFlags())
        }
    }
}
