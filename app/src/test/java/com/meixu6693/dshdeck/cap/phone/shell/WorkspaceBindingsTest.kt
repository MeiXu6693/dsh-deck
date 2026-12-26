package com.meixu6693.dshdeck.cap.phone.shell

import org.junit.Assert.*
import org.junit.Test

class WorkspaceBindingsTest {
    @Test fun delayedReleaseFromPreviousHelperCannotCloseReusedNumber() {
        val map = WorkspaceBindings()
        map.bind("before", 2)
        val first = map.open(1)
        map.bind("after", 2)
        val second = map.open(1)
        assertNotEquals(first, second)
        assertNull(map[first])
        map.release(first)
        assertEquals(1L, map[second])
        map.release(second)
        assertNull(map[second])
    }

    @Test fun samePolicyResyncKeepsHandlesButRevocationAndRestoreDoNot() {
        val map = WorkspaceBindings()
        map.bind("helper", 4)
        val first = map.open(42)
        map.bind("helper", 4)
        assertEquals(42L, map[first])
        map.bind("helper", 5)
        assertNull(map[first])
        map.bind("helper", 6)
        val restored = map.open(42)
        assertNull(map[first])
        assertEquals(42L, map[restored])
    }
}
