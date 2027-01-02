package com.meixu6693.dshdeck.ui.notify

import com.meixu6693.dshdeck.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class DeckNotifyTest {
    @Test fun runtimeProgressUsesLinkedSmallIcon() {
        // Android rejects progress notifications with a zero small icon.
        assertNotEquals(0, DeckNotify.ICON)
        assertEquals(R.drawable.ic_notification, DeckNotify.ICON)
    }
}
