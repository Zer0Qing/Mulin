package io.zer0.muse.asr.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BoundedAsrPcmTest {
    @Test
    fun oneMinuteAtNativeSampleRateCapsEvenWhenChunksDoNotAlign() {
        val pcm = BoundedAsrPcm(16_000)
        val chunk = ByteArray(11_000) { 42 }

        repeat(174) { assertFalse(pcm.append(chunk, chunk.size)) }
        assertTrue(pcm.append(chunk, chunk.size))
        assertTrue(pcm.append(byteArrayOf(0, 0), 2))

        val captured = pcm.toByteArray()
        assertEquals(1_920_000, captured.size)
        assertEquals(42, captured.last().toInt())
    }
}
