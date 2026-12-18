package io.zer0.muse.util

import io.zer0.muse.ui.chat.MAX_REF_IMAGE_BYTES
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

class BoundedImageCopyTest {
    private class UnknownLength(val size: Int, val beforeRead: () -> Unit = {}) : InputStream() {
        var consumed = 0
        override fun read(): Int = error("unexpected single byte read")
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            beforeRead()
            if (consumed == size) return -1
            val n = minOf(size - consumed, length)
            consumed += n
            return n
        }
    }

    private class Sink : OutputStream() {
        var written = 0
        override fun write(byte: Int) {
            written++
        }
        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            written += length
        }
    }

    @Test
    fun unknownLengthsNeverReadPastOneExtraByte() = runTest {
        val limit = MAX_REF_IMAGE_BYTES
        assertEquals(5 * 1024 * 1024, limit)
        for (size in listOf(0, 1, limit, limit + 1, Int.MAX_VALUE)) {
            val source = UnknownLength(size)
            val sink = Sink()
            val result = runCatching { source.copyImageTo(sink, limit) { "invalid" } }
            assertEquals(minOf(size, limit + 1), source.consumed)
            if (size in 1..limit) {
                assertEquals(size, result.getOrThrow())
                assertEquals(size, sink.written)
            } else {
                assertTrue(result.exceptionOrNull() is IOException)
                assertTrue(sink.written <= limit)
            }
        }
    }

    @Test
    fun cancellationDuringReadPreventsAnotherWrite() = runTest {
        val sink = Sink()
        val job = launch {
            val owner = requireNotNull(currentCoroutineContext()[Job])
            val input = UnknownLength(Int.MAX_VALUE) { owner.cancel(CancellationException("left picker")) }
            input.copyImageTo(sink, MAX_REF_IMAGE_BYTES) { "invalid" }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(0, sink.written)
    }
}
