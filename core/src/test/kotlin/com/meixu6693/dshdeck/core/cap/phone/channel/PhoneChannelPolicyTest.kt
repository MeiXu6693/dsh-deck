package com.meixu6693.dshdeck.core.cap.phone.channel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneChannelPolicyTest {
    private val policy = PhoneChannelPolicy()

    private val all = setOf(
        PhoneCapability.OBSERVE, PhoneCapability.SCREENSHOT, PhoneCapability.INPUT,
        PhoneCapability.LAUNCH_APP, PhoneCapability.SYSTEM_COMMAND,
    )
    private val a11y = setOf(PhoneCapability.OBSERVE, PhoneCapability.SCREENSHOT, PhoneCapability.INPUT)
    private val shell = all

    private fun state(channel: PhoneChannel, ready: Boolean = true, caps: Set<PhoneCapability>) =
        ChannelState(channel, ready, caps)

    @Test
    fun `reading prefers accessibility even when shell succeeded last`() {
        val selected = policy.select(
            PhoneCapability.OBSERVE,
            listOf(state(PhoneChannel.Accessibility, caps = a11y), state(PhoneChannel.Shizuku, caps = shell)),
            lastSuccess = PhoneChannel.Shizuku,
        )
        assertEquals(PhoneChannel.Accessibility, selected)
    }

    @Test
    fun `input reuses the last successful channel`() {
        val selected = policy.select(
            PhoneCapability.INPUT,
            listOf(state(PhoneChannel.Accessibility, caps = a11y), state(PhoneChannel.WirelessAdb, caps = shell)),
            lastSuccess = PhoneChannel.WirelessAdb,
        )
        assertEquals(PhoneChannel.WirelessAdb, selected)
    }

    @Test
    fun `skips channels that are not ready`() {
        val selected = policy.select(
            PhoneCapability.INPUT,
            listOf(
                state(PhoneChannel.Accessibility, ready = false, caps = a11y),
                state(PhoneChannel.Shizuku, ready = false, caps = shell),
                state(PhoneChannel.WirelessAdb, ready = true, caps = shell),
            ),
        )
        assertEquals(PhoneChannel.WirelessAdb, selected)
    }

    @Test
    fun `falls back to shell when accessibility cannot launch apps`() {
        val selected = policy.select(
            PhoneCapability.LAUNCH_APP,
            listOf(state(PhoneChannel.Accessibility, caps = a11y), state(PhoneChannel.Shizuku, caps = shell)),
        )
        assertEquals(PhoneChannel.Shizuku, selected)
    }

    @Test
    fun `returns null when nothing is available`() {
        assertNull(policy.select(PhoneCapability.SYSTEM_COMMAND, emptyList()))
        assertTrue(policy.candidates(PhoneCapability.SYSTEM_COMMAND, listOf(state(PhoneChannel.Accessibility, caps = a11y))).isEmpty())
    }

    @Test
    fun `deduplicates the ordered candidate list`() {
        val candidates = policy.candidates(
            PhoneCapability.INPUT,
            listOf(state(PhoneChannel.Accessibility, caps = a11y), state(PhoneChannel.Shizuku, caps = shell)),
            lastSuccess = PhoneChannel.Accessibility,
        )
        assertEquals(listOf(PhoneChannel.Accessibility, PhoneChannel.Shizuku), candidates)
    }
}