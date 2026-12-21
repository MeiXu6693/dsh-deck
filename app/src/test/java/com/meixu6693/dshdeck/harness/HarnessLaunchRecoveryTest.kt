package com.meixu6693.dshdeck.harness

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HarnessLaunchRecoveryTest {
    @Test
    fun onlyLaunchUncertaintyRecoversWhenAnAndroidUseObservationFindsNoWindow() {
        assertTrue(canClearLaunchJournal("phone_launch_app", observation = true, androidUse = true, hasWindow = false))
        assertFalse(canClearLaunchJournal("phone_tap", observation = true, androidUse = true, hasWindow = false))
        assertFalse(canClearLaunchJournal("phone_launch_app", observation = false, androidUse = true, hasWindow = false))
        assertFalse(canClearLaunchJournal("phone_launch_app", observation = true, androidUse = false, hasWindow = false))
        assertFalse(canClearLaunchJournal("phone_launch_app", observation = true, androidUse = true, hasWindow = true))
        assertFalse(canClearLaunchJournal(null, observation = true, androidUse = true, hasWindow = false))
    }
}
