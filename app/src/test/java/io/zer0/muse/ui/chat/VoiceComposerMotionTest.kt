package io.zer0.muse.ui.chat

import io.zer0.muse.asr.ASRStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceComposerMotionTest {
    @Test
    fun cancellingCanBeReversedAndCrossedAgainWithinOneHold() {
        val swipe = VoiceCancelSwipe(threshold = 48f)
        swipe.move(24f)
        assertEquals(0.5f, swipe.progress, 0f)
        assertFalse(swipe.cancelling)

        swipe.move(30f)
        assertEquals(1f, swipe.progress, 0f)
        assertTrue(swipe.cancelling)

        swipe.move(-18f)
        assertEquals(0.75f, swipe.progress, 0f)
        assertFalse(swipe.cancelling)

        swipe.move(20f)
        assertTrue(swipe.cancelling)
        swipe.move(-60f)
        assertEquals(0f, swipe.progress, 0f)
        assertFalse(swipe.cancelling)
    }

    @Test
    fun reachingTheThresholdStillSendsAndOvershootMustBeRetraced() {
        val swipe = VoiceCancelSwipe(threshold = 48f)
        swipe.move(48f)
        assertFalse(swipe.cancelling)
        swipe.move(48f)
        swipe.move(-30f)
        assertEquals(1f, swipe.progress, 0f)
        assertTrue(swipe.cancelling)
        swipe.move(-18f)
        assertFalse(swipe.cancelling)
    }

    @Test
    fun waveformRequiresPcmFromAnActiveCapture() {
        val realSilence = listOf(0f)
        assertFalse(hasVoiceCapture(ASRStatus.Listening, emptyList()))
        assertTrue(hasVoiceCapture(ASRStatus.Listening, realSilence))
        assertTrue(hasVoiceCapture(ASRStatus.Reconnecting, realSilence))
        assertFalse(hasVoiceCapture(ASRStatus.Connecting, realSilence))
        assertFalse(hasVoiceCapture(ASRStatus.Stopping, realSilence))
        assertFalse(hasVoiceCapture(ASRStatus.Idle, realSilence))
        assertFalse(hasVoiceCapture(ASRStatus.Error, realSilence))
    }

    @Test
    fun systemHoldAndRecognitionKeepStatusWithoutClaimingMicrophoneCapture() {
        assertTrue(ASRStatus.Idle.showsVoiceStatus(holding = true))
        assertTrue(ASRStatus.Connecting.showsVoiceStatus(holding = false))
        assertTrue(ASRStatus.Reconnecting.showsVoiceStatus(holding = false))
        assertTrue(ASRStatus.Stopping.showsVoiceStatus(holding = false))
        assertFalse(ASRStatus.Idle.showsVoiceStatus(holding = false))
        assertFalse(ASRStatus.Error.showsVoiceStatus(holding = false))
    }
}
