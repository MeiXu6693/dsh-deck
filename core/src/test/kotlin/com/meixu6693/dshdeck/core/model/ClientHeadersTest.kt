package com.meixu6693.dshdeck.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ClientHeadersTest {
    private val session = ModelSession.of("conversation-1")

    @Test fun sessionIdIsStablePerConversationAndOpaque() {
        assertEquals(ModelSession.of("c-1"), ModelSession.of("c-1"))
        assertNotEquals(ModelSession.of("c-1"), ModelSession.of("c-2"))
        assertFalse("raw id is not sent", ModelSession.of("c-1").id.contains("c-1"))
        assertNotEquals(ModelSession.fresh(), ModelSession.fresh())
    }

    @Test fun noSessionHeaderUnlessDeclared() {
        assertEquals(mapOf("User-Agent" to "Deck/1"), ClientHeaders.of("Deck/1", null, session))
        assertEquals(mapOf("User-Agent" to "Deck/1"), ClientHeaders.of("Deck/1", " ", session))
        assertEquals(session.id, ClientHeaders.of("Deck/1", "x-s", session)["x-s"])
    }
}
