package io.zer0.muse.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class LiveBargeInDetectorTest {
    @Test
    fun sustainedActivityTriggersOncePerPlaybackWithUnevenPackets() {
        val detector = LiveBargeInDetector()
        assertFalse(detector.read(signal, signal.size, 12L))
        val speech = signal + signal + signal + quiet + signal + signal + signal + signal
        val signals = speech.asList().chunked(334).map { it.toByteArray() }
        assertTrue(signals.count { detector.read(it, it.size, 12L) } == 1)
        repeat(12) { assertFalse(detector.read(signal, signal.size, 12L)) }

        assertTrue((1..8).count { detector.read(signal, signal.size, 13L) } == 1)
    }

    @Test
    fun ignoresStartupTransientBurstsAndDcOffset() {
        val detector = LiveBargeInDetector()
        repeat(2) { assertFalse(detector.read(signal, signal.size, 12L)) }
        repeat(40) { frame ->
            val pcm = when {
                frame % 7 == 0 -> signal
                frame % 2 == 0 -> dcOffset
                else -> quiet
            }
            assertFalse(detector.read(pcm, pcm.size, 12L))
        }
    }

    @Test
    fun noPlaybackOrChangedPlaybackCannotCarryAnActivityCandidate() {
        val detector = LiveBargeInDetector()
        repeat(30) { assertFalse(detector.read(signal, signal.size, null)) }
        repeat(7) { assertFalse(detector.read(signal, signal.size, 12L)) }
        repeat(7) { assertFalse(detector.read(signal, signal.size, 13L)) }
        assertFalse(detector.read(signal, signal.size, null))
        repeat(7) { assertFalse(detector.read(signal, signal.size, 13L)) }
        assertTrue(detector.read(signal, signal.size, 13L))
    }

    @Test
    fun steadyBackgroundStaysBelowTheAdaptiveThreshold() {
        val detector = LiveBargeInDetector()
        val background = pcm { index -> if (index % 10 < 5) 435 else -435 }
        repeat(30) { assertFalse(detector.read(background, background.size, null)) }
        repeat(30) { assertFalse(detector.read(background, background.size, 12L)) }
        assertTrue((1..6).count { detector.read(signal, signal.size, 12L) } == 1)
    }

    @Test
    fun sendsPreRollOnceWhenSpeechInterruptsPlayback() {
        val gate = LivePlaybackGate()
        repeat(2) { assertNull(gate.read(quiet, 7L, canSeparateSpeech = true, now = it * 20L)) }
        repeat(5) { assertNull(gate.read(signal, 7L, canSeparateSpeech = true, now = 40L + it * 20L)) }
        val speech = checkNotNull(gate.read(signal, 7L, canSeparateSpeech = true, now = 140L))
        assertEquals(7L, speech.interruptPlayback)
        assertEquals(listOf(quiet, quiet) + List(6) { signal }, speech.frames)
        assertNull(gate.read(signal, 7L, canSeparateSpeech = true, now = 160L))
        assertEquals(listOf(signal), gate.read(signal, null, canSeparateSpeech = true, now = 180L)?.frames)
    }

    @Test
    fun suppressesSpeakerEchoAndTailWhenSpeechCannotBeSeparated() {
        val gate = LivePlaybackGate()
        repeat(30) { assertNull(gate.read(signal, 8L, canSeparateSpeech = false, now = it * 20L)) }
        assertNull(gate.read(signal, null, canSeparateSpeech = false, now = 600L))
        assertNull(gate.read(signal, null, canSeparateSpeech = false, now = 680L))
        assertEquals(listOf(signal), gate.read(signal, null, canSeparateSpeech = false, now = 700L)?.frames)
    }

    @Test
    fun resetEchoDropsPendingPrerollAndWaitsForNewEchoTail() {
        val gate = LivePlaybackGate()
        repeat(2) { assertNull(gate.read(quiet, 7L, canSeparateSpeech = true, now = it * 20L)) }
        repeat(5) { assertNull(gate.read(signal, 7L, canSeparateSpeech = true, now = 40L + it * 20L)) }
        gate.resetEcho(200L)
        // 路由变化后的回声尾窗口内不向服务端上送，也不误打断。
        assertNull(gate.read(signal, null, canSeparateSpeech = true, now = 220L))
        assertEquals(listOf(signal), gate.read(signal, null, canSeparateSpeech = true, now = 320L)?.frames)
    }

    private val signal = pcm { (4_000 * sin(2 * PI * 185 * it / LIVE_SAMPLE_RATE)).toInt() }
    private val quiet = pcm { 0 }
    private val dcOffset = pcm { 5_000 }

    private fun pcm(valueAt: (Int) -> Int): ByteArray = ByteArray(LIVE_SAMPLE_RATE / 50 * 2).apply {
        for (index in 0 until size / 2) {
            val value = valueAt(index)
            this[index * 2] = value.toByte()
            this[index * 2 + 1] = (value shr 8).toByte()
        }
    }
}
