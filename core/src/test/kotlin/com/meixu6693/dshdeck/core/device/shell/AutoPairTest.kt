package com.meixu6693.dshdeck.core.device.shell

import org.junit.Assert.assertEquals
import org.junit.Test

class AutoPairTest {
    @Test
    fun pairedWinsOverEverything() {
        assertEquals(AutoPair.Step.Reconnect, AutoPair.step(paired = true, wirelessOn = false, accessibility = false))
        assertEquals(AutoPair.Step.Reconnect, AutoPair.step(paired = true, wirelessOn = true, accessibility = true))
    }

    @Test
    fun autoPairNeedsWirelessAndAccessibility() {
        assertEquals(AutoPair.Step.AutoPair, AutoPair.step(paired = false, wirelessOn = true, accessibility = true))
        assertEquals(AutoPair.Step.Manual, AutoPair.step(paired = false, wirelessOn = false, accessibility = true))
        assertEquals(AutoPair.Step.Manual, AutoPair.step(paired = false, wirelessOn = true, accessibility = false))
    }
}
