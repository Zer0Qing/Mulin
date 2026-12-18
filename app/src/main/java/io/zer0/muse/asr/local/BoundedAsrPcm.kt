package io.zer0.muse.asr.local

import java.io.ByteArrayOutputStream

internal class BoundedAsrPcm(sampleRate: Int) {
    private val maxBytes = sampleRate * Short.SIZE_BYTES * MAX_CAPTURE_SECONDS
    private val bytes = ByteArrayOutputStream()

    /** Return true when the capture reaches the duration limit. */
    fun append(chunk: ByteArray, count: Int): Boolean {
        val accepted = minOf(count, maxBytes - bytes.size())
        bytes.write(chunk, 0, accepted)
        return bytes.size() == maxBytes
    }

    fun toByteArray(): ByteArray = bytes.toByteArray()

    private companion object {
        const val MAX_CAPTURE_SECONDS = 60
    }
}
