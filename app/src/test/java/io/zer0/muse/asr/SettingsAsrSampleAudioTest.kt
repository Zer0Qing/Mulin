package io.zer0.muse.asr

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsAsrSampleAudioTest {
    @Test
    fun `sample capture uses the selected engine rate and PCM playback duration`() {
        assertEquals(16_000, AsrConfig(provider = AsrProviderType.LOCAL_SENSEVOICE, sampleRate = 8_000).sampleCaptureRate())
        assertEquals(24_000, AsrConfig(provider = AsrProviderType.OPENAI_REALTIME, sampleRate = 16_000).sampleCaptureRate())
        assertEquals(48_000, AsrConfig(provider = AsrProviderType.OPENAI_WHISPER, sampleRate = 48_000).sampleCaptureRate())
        assertEquals(1_500L, SettingsAsrSample(ByteArray(72_000), sampleRate = 24_000).durationMs)
    }
}
