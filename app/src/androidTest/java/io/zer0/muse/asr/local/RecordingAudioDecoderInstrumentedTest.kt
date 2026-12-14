package io.zer0.muse.asr.local

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(AndroidJUnit4::class)
class RecordingAudioDecoderInstrumentedTest {
    @Test
    fun rawWaveFileProducesTwoTimestampedSegmentsAndReportsFileProgress() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("recording-segments", ".wav", context.cacheDir)
        try {
            file.writeBytes(testWave())
            val segments = mutableListOf<RecordingPcmSegment>()
            val progress = mutableListOf<Long>()
            RecordingAudioDecoder().read(
                context,
                Uri.fromFile(file),
                onSegment = { segments.add(it) },
                onProgress = { processed, _ -> progress.add(processed) },
            )
            assertEquals(2, segments.size)
            assertTrue(segments.first().startUs in 350_000..500_000)
            assertTrue(segments.last().startUs in 1_850_000..2_000_000)
            assertTrue(progress.last() >= 2_500L)
        } finally {
            assertTrue(file.delete())
        }
    }

    @Test
    fun wholeFileDecodeIncludesSilenceAndRejectsBrokenContainers() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("workspace-decode", ".wav", context.cacheDir)
        try {
            val input = testWave()
            file.writeBytes(input)
            val wave = io.zer0.muse.tools.WorkspaceWave()
            RecordingAudioDecoder().read(
                context,
                Uri.fromFile(file),
                onPcm = wave::append,
                onSegment = { error("Unexpected speech segmentation") },
                onProgress = { _, _ -> },
            )
            org.junit.Assert.assertArrayEquals(input, wave.finish())
            file.writeBytes(byteArrayOf(1, 2, 3))
            val broken = io.zer0.muse.tools.WorkspaceWave()
            runCatching {
                RecordingAudioDecoder().read(
                    context,
                    Uri.fromFile(file),
                    onPcm = broken::append,
                    onSegment = {},
                    onProgress = { _, _ -> },
                )
            }
            org.junit.Assert.assertNull(broken.finish())
        } finally {
            assertTrue(file.delete())
        }
    }

    @Test
    fun compressedSilenceIsDecodedToMonoWaveBeforeTranscription() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("workspace-decode", ".mp3", context.cacheDir)
        try {
            // MPEG-1 Layer III 静音帧不含语音，整段解码仍应保留音频时长。
            val frame = ByteArray(417)
            byteArrayOf(0xff.toByte(), 0xfb.toByte(), 0x90.toByte(), 0xc0.toByte()).copyInto(frame)
            file.outputStream().use { stream -> repeat(40) { stream.write(frame) } }
            val wave = io.zer0.muse.tools.WorkspaceWave()
            RecordingAudioDecoder().read(
                context,
                Uri.fromFile(file),
                onPcm = wave::append,
                onSegment = { error("Unexpected speech segmentation") },
                onProgress = { _, _ -> },
            )
            val (samples, rate) = checkNotNull(parseWavPcm(checkNotNull(wave.finish())))
            assertEquals(44_100, rate)
            assertTrue(samples.isNotEmpty())
        } finally {
            assertTrue(file.delete())
        }
    }

    private fun testWave(): ByteArray {
        val rate = 16_000
        val count = rate * 3
        val pcmSize = count * Short.SIZE_BYTES
        val output = ByteBuffer.allocate(44 + pcmSize).order(ByteOrder.LITTLE_ENDIAN)
        output.put("RIFF".encodeToByteArray()).putInt(36 + pcmSize)
        output.put("WAVEfmt ".encodeToByteArray()).putInt(16).putShort(1).putShort(1)
        output.putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        output.put("data".encodeToByteArray()).putInt(pcmSize)
        repeat(count) { index ->
            val active = index in 8_000 until 16_000 || index in 32_000 until 40_000
            output.putShort(if (!active) 0 else if (index % 80 < 40) 1000 else -1000)
        }
        return output.array()
    }
}
