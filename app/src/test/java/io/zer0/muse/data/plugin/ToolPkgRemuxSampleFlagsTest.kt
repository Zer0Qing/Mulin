package io.zer0.muse.data.plugin

import android.media.MediaCodec
import android.media.MediaExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ToolPkgRemuxSampleFlagsTest {
    @Test fun mapsCompleteSamplesToMuxerFlags() {
        assertEquals(0, ToolPkgMediaConvert.muxerSampleFlags(0))
        assertEquals(
            MediaCodec.BUFFER_FLAG_KEY_FRAME,
            ToolPkgMediaConvert.muxerSampleFlags(MediaExtractor.SAMPLE_FLAG_SYNC),
        )
    }

    @Test fun rejectsUnsupportedFlagsEvenWhenTheSampleIsMarkedSync() {
        val unsupported = listOf(
            MediaExtractor.SAMPLE_FLAG_ENCRYPTED,
            MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME,
            1 shl 16,
        )
        for (flag in unsupported) {
            assertThrows(IllegalArgumentException::class.java) { ToolPkgMediaConvert.muxerSampleFlags(flag) }
            assertThrows(IllegalArgumentException::class.java) {
                ToolPkgMediaConvert.muxerSampleFlags(flag or MediaExtractor.SAMPLE_FLAG_SYNC)
            }
        }
    }
}
