package com.meixu6693.dshdeck.core.cap.phone.channel

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneChannelCatalogTest {
    @Test
    fun `accessibility covers reading and input but not launching`() {
        val caps = PhoneChannelCatalog.capabilities(PhoneChannel.Accessibility)
        assertTrue(PhoneCapability.OBSERVE in caps)
        assertTrue(PhoneCapability.INPUT in caps)
        assertFalse(PhoneCapability.LAUNCH_APP in caps)
        assertFalse(PhoneCapability.SYSTEM_COMMAND in caps)
    }

    @Test
    fun `shell channels cover every capability`() {
        listOf(PhoneChannel.Shizuku, PhoneChannel.WirelessAdb).forEach { channel ->
            val caps = PhoneChannelCatalog.capabilities(channel)
            PhoneCapability.entries.forEach { assertTrue("$channel missing $it", it in caps) }
        }
    }

    @Test
    fun `launching fails without a shell channel`() {
        assertFalse(PhoneChannelCatalog.canPerform(PhoneCapability.LAUNCH_APP, true, false, false))
        assertTrue(PhoneChannelCatalog.canPerform(PhoneCapability.LAUNCH_APP, false, false, true))
    }

    @Test
    fun `observation works through accessibility alone`() {
        assertTrue(PhoneChannelCatalog.canPerform(PhoneCapability.OBSERVE, true, false, false))
        assertFalse(PhoneChannelCatalog.canPerform(PhoneCapability.OBSERVE, false, false, false))
    }

    @Test
    fun `states reflect readiness flags`() {
        val states = PhoneChannelCatalog.states(accessibilityReady = false, shizukuReady = true, wirelessAdbReady = false)
        assertTrue(states.single { it.channel == PhoneChannel.Shizuku }.ready)
        assertFalse(states.single { it.channel == PhoneChannel.Accessibility }.ready)
    }
}