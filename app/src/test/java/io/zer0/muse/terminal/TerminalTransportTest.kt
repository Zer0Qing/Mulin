package io.zer0.muse.terminal

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

class TerminalTransportTest {
    @Test
    fun ptyDistinguishesBlockedBeforeWriteFromPartialInput() {
        assertEquals(
            TerminalWriteResult.NOT_WRITTEN,
            writePtyInput(4, { false }, {}) { _, _ ->
                error("inactive input reached the transport")
            },
        )
        assertEquals(TerminalWriteResult.NOT_WRITTEN, writePtyInput(4, { true }, {}) { _, _ -> 0 })
        val offsets = mutableListOf<Pair<Int, Int>>()
        val result = writePtyInput(4, { offsets.isEmpty() }, {}) { offset, count ->
            offsets += offset to count
            2
        }
        assertEquals(TerminalWriteResult.UNCONFIRMED, result)
        assertEquals(listOf(0 to 4), offsets)
    }

    @Test
    fun ptyResumesAtTheNextByteAfterAShortWrite() {
        val offsets = mutableListOf<Pair<Int, Int>>()
        val result = writePtyInput(5, { true }, {}) { offset, count ->
            offsets += offset to count
            minOf(count, 3)
        }
        assertEquals(TerminalWriteResult.WRITTEN, result)
        assertEquals(listOf(0 to 5, 3 to 2), offsets)
    }

    @Test
    fun pipeFlushFailureLeavesDeliveryUnconfirmedWithoutASecondWrite() {
        val output = object : ByteArrayOutputStream() {
            var attempts = 0
            override fun flush() {
                attempts++
                throw IOException("fake flush failure")
            }
        }
        val terminal = PipeTerminalTransport(FakeProcess(output))
        val input = "input\n".encodeToByteArray()
        assertEquals(TerminalWriteResult.NOT_WRITTEN, terminal.write(input) { false })
        assertEquals(0, output.size())
        assertEquals(TerminalWriteResult.UNCONFIRMED, terminal.write(input) { true })
        assertEquals(1, output.attempts)
        assertEquals("input\n", output.toString(Charsets.UTF_8.name()))
    }

    private class FakeProcess(private val output: OutputStream) : Process() {
        override fun getOutputStream(): OutputStream = output
        override fun getInputStream(): InputStream = InputStream.nullInputStream()
        override fun getErrorStream(): InputStream = InputStream.nullInputStream()
        override fun waitFor(): Int = 0
        override fun exitValue(): Int = 0
        override fun destroy() = Unit
    }
}
