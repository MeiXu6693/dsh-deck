package com.meixu6693.dshdeck.voice

import android.media.MediaRecorder
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PcmRecorderTest {
    @Test
    fun recordsMonoPcmFromMicrophoneIn50msChunks() {
        val r = PcmRecorder()
        assertEquals(MediaRecorder.AudioSource.MIC, r.inputSource)
        assertEquals(800, r.chunkSamples)
        assertFalse(r.silenced)
    }

    @Test
    fun cancellingAnIdleRecorderLeavesNoSamples() = runTest {
        val recorder = PcmRecorder()
        recorder.cancel()
        recorder.cancel()
        assertEquals(0, recorder.stop().size)
        assertEquals(0, recorder.stop().size)
    }

    @Test
    fun chunkMsDrivesChunkSize() {
        assertEquals(320, PcmRecorder(chunkMs = 20).chunkSamples)
        assertEquals(800, PcmRecorder(chunkMs = 50).chunkSamples)
    }
}
