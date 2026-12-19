package com.meixu6693.dshdeck.cap.sandbox

import org.junit.Assert.*
import org.junit.Test

class AptProgressTest {
    @Test fun nativePercentageIsPerAttemptAndIgnoresMalformedOrLateEvents() {
        val p = AptProgress("fetch")
        p.accept("dlstatus:2:12.2500:message")
        assertNull(p.percent)
        p.accept("DECK_APT_FETCH")
        p.accept("dlstatus:2:48.1250:Retrieving file 2 of 3")
        p.accept("DECK_APT_RATE 200000")
        for (line in listOf("dlstatus:2:40.0000:x", "dlstatus:2:101:x", "dlstatus:2:NaN:x",
            "dlstatus:2:-1:x", "dlstatus:2:1e2:x", "DECK_APT_RATE -4", "DECK_APT_RATE 12 extra")) p.accept(line)
        assertEquals(48, p.percent)
        assertEquals(200000L, p.rate)
        assertFalse(p.complete)
        p.accept("DECK_APT_DOWNLOADED")
        p.accept("dlstatus:2:100.0000:x")
        assertEquals(48, p.percent)
        assertTrue(p.complete)
        assertNull(AptProgress("fetch").percent)
    }

    @Test fun successRequiresOrderedMilestonesAndNoFailure() {
        val p = AptProgress("finish")
        p.accept("DECK_DEBIAN_OK")
        p.accept("DECK_APT_INSTALLED")
        p.accept("DECK_APT_UNPACK")
        p.accept("DECK_BWRAP_OK")
        assertFalse(p.complete)
        p.accept("DECK_APT_INSTALLED")
        assertTrue(p.verifying)
        p.accept("DECK_BWRAP_OK")
        p.accept("DECK_DEBIAN_OK spoof")
        assertFalse(p.complete)
        p.accept("DECK_DEBIAN_OK")
        assertTrue(p.complete)
        val bad = AptProgress("index")
        bad.accept("DECK_APT_FAIL signature")
        bad.accept("DECK_APT_INDEXED")
        assertFalse(bad.complete)
        assertEquals("signature", bad.failure)
    }

    @Test fun onlyTheLiveDownloadCanRequestRotation() {
        for (phase in listOf("index","fetch","finish")) {
            val p = AptProgress(phase)
            p.accept("DECK_APT_RETRY slow")
            assertNull(p.retry)
            p.accept("DECK_APT_FETCH")
            p.accept("DECK_APT_RETRY forged")
            assertNull(p.retry)
            p.accept("DECK_APT_RETRY stalled")
            assertEquals(if (phase == "fetch") "stalled" else null, p.retry)
            p.accept("DECK_APT_FAIL integrity")
            assertNull(p.retry)
        }
    }
}
