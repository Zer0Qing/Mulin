package io.zer0.muse.asr

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.R
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioInputRecoveryTest {
    @Test
    fun failedReadDiscardsPartialSpeechAndNewClipCanStart() {
        val clip = ComposerPcm()
        val bytes = byteArrayOf(1, 2, 3, 4)
        clip.read(bytes) { bytes.size }
        clip.read(bytes) { -3 }
        assertNull(clip.committedBytes())
        assertEquals(0, clip.size())
        val retry = ComposerPcm()
        retry.read(bytes) { 2 }
        assertArrayEquals(byteArrayOf(1, 2), retry.committedBytes())
    }

    @Test
    fun holdStopsPlaybackBeforeOpeningMicrophoneOnlyForCurrentRecipient() = runTest {
        val context = mockk<Context>()
        every { context.getString(R.string.asr_error_mic_init_failed) } returns "failed"
        val order = mutableListOf<String>()
        val capture = ComposerAudioCapture(context, backgroundScope, openMic = { _, _ ->
            order.add("mic")
            null
        }) { order.add("stop") }
        assertFalse(capture.start(AsrConfig(), { false }, { error("no speech") }))
        assertTrue(order.isEmpty())
        assertFalse(capture.start(AsrConfig(), { true }, { error("no speech") }))
        assertEquals(listOf("stop", "mic"), order)
    }

    private val request = AsrConfig(
        provider = AsrProviderType.DASHSCOPE_FILE,
        apiKey = "fake",
        fileAudioUrl = "https://example.invalid/clip.wav",
        pollTimeoutMs = 10_000L,
    )

    private class FakeClient(val waitMs: Long) : AsrClient {
        var closed = false
        override suspend fun recognize(audioData: ByteArray, sampleRate: Int): AsrResult {
            delay(waitMs)
            return AsrResult("text")
        }
        override fun close() {
            closed = true
        }
    }

    @Test
    fun fileTranscriptionRequiresValidInputAndClosesOnEveryExit() = runTest {
        assertFalse(request.copy(fileAudioUrl = "file:///clip").canSubmitFile())
        assertFalse(request.copy(baseUrl = "https://other.invalid").canSubmitFile())
        assertFalse(request.copy(pollIntervalMs = 0).canSubmitFile())
        val success = FakeClient(50)
        assertEquals(FileTranscription.Done("text"), transcribeLink(request) { success })
        assertTrue(success.closed)
        val slow = FakeClient(60_000)
        assertEquals(FileTranscription.Timeout, transcribeLink(request) { slow })
        assertTrue(slow.closed)
        val cancelled = FakeClient(60_000)
        val job = launch { transcribeLink(request) { cancelled } }
        runCurrent()
        job.cancelAndJoin()
        assertTrue(cancelled.closed)
    }
}
