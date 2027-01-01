package com.meixu6693.dshdeck.webshell

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewVoiceGateTest {
    @Test fun aBackgroundTurnStaysActiveUntilTheLastPendingQuestionIsGone() {
        val page = VoicePageActivity()
        page.foreground = true
        page.running = true
        page.foreground = false
        assertTrue(page.active)
        page.pending = true
        page.running = false
        assertTrue(page.active)
        page.pending = false
        assertFalse(page.active)
    }

    @Test fun backgroundPressResumesOnlyForTheLifetimeOfTheGestureAndReview() {
        val page = VoicePageActivity()
        assertFalse(page.active)
        page.foreground = true
        assertTrue(page.active)
        page.foreground = false
        assertFalse(page.active)
        page.dictating = true
        assertTrue(page.active)
        page.foreground = true
        page.foreground = false
        assertTrue(page.active)
        page.dictating = false
        assertFalse(page.active)
    }

    @Test fun returningToThePageBeforeDismissalDoesNotPauseIt() {
        val page = VoicePageActivity()
        page.dictating = true
        page.foreground = true
        page.dictating = false
        assertTrue(page.active)
    }

    @Test fun capsuleCanStartWithoutAComposerButPreviewRequiresItsOwnSession() {
        assertTrue(PreviewVoiceGate.canStart(true, null))
        assertTrue(PreviewVoiceGate.canStart(true, "busy"))
        assertFalse(PreviewVoiceGate.canStart(false, ""))
        assertTrue(PreviewVoiceGate.canStart(false, "preview"))
    }

    @Test fun reviewCannotSendWithoutConfirmationOrAfterDismissal() {
        val gate = PreviewVoiceGate()
        assertFalse(gate.confirm(0))
        assertFalse(gate.review(1))
        assertTrue(gate.ready())
        assertTrue(gate.release())
        assertFalse(gate.confirm(0))
        assertFalse(gate.review(0))
        assertTrue(gate.review(1))
        gate.cancel()
        assertFalse(gate.confirm(0))
    }

    @Test fun oneConfirmationForAnAdvertisedTargetOnly() {
        val gate = PreviewVoiceGate()
        assertTrue(gate.ready())
        assertTrue(gate.release())
        assertTrue(gate.review(2))
        assertFalse(gate.review(1))
        assertFalse(gate.confirm(-1))
        assertFalse(gate.confirm(2))
        assertTrue(gate.confirm(1))
        assertTrue(gate.sending)
        assertFalse(gate.confirm(1))
        assertFalse(gate.confirm(0))
    }

    @Test fun wakeStartsListeningOnceAfterTheReplyAndNeverOnALateCompletion() {
        val gate = PreviewVoiceGate()
        assertFalse(gate.replyFinished())
        assertTrue(gate.ready(reply = true))
        assertFalse(gate.ready())
        assertFalse(gate.acceptsResult)
        assertTrue(gate.replyFinished())
        assertFalse(gate.replyFinished())
        assertTrue(gate.release())
        assertTrue(gate.acceptsResult)
        assertFalse(gate.replyFinished())
    }

    @Test fun cancellingOrReleasingDuringReplyNeverOpensTheMicrophone() {
        for (cancel in listOf(true, false)) {
            val gate = PreviewVoiceGate()
            assertTrue(gate.ready(reply = true))
            if (cancel) gate.cancel() else assertFalse(gate.release())
            assertFalse(gate.replyFinished())
            assertFalse(gate.release())
            assertFalse(gate.acceptsResult)
        }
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
