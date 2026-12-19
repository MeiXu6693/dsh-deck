package com.meixu6693.dshdeck.webshell

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewVoiceGateTest {
    @Test fun onlyTheOpenComposerCanReceiveVoice() {
        assertFalse(PreviewVoiceGate.matches(null, "a"))
        assertFalse(PreviewVoiceGate.matches("", ""))
        assertFalse(PreviewVoiceGate.matches("workspace.a", "a"))
        assertTrue(PreviewVoiceGate.matches("a", "a"))
    }

    @Test fun releaseBeforeReadyNeverStartsRecording() {
        val gate = PreviewVoiceGate()
        assertFalse(gate.release())
        assertFalse(gate.ready())
        assertFalse(gate.acceptsResult)
    }

    @Test fun captureAndReleaseAreSingleShot() {
        val gate = PreviewVoiceGate()
        assertFalse(gate.acceptsResult)
        assertTrue(gate.ready())
        assertFalse(gate.ready())
        assertTrue(gate.release())
        assertFalse(gate.release())
        assertTrue(gate.acceptsResult)
        gate.cancel()
        assertFalse(gate.acceptsResult)
    }

    @Test fun smallMotionKeepsRecordingButSlidingAwayCancelsOnRelease() {
        assertFalse(PreviewVoiceGate.outside(36f, 40f, 2f))
        assertTrue(PreviewVoiceGate.outside(-144f, 0f, 2f))
        assertTrue(PreviewVoiceGate.outside(0f, 144f, 2f))
        assertFalse(PreviewVoiceGate.outside(0f, 0f, 2f))
    }

    @Test fun cancelDisarmsPendingAndLiveGestures() {
        for (ready in listOf(false, true)) {
            val gate = PreviewVoiceGate()
            if (ready) gate.ready()
            gate.cancel()
            assertFalse(gate.ready())
            assertFalse(gate.release())
            assertFalse(gate.acceptsResult)
        }
    }
}
