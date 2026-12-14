package io.zer0.muse.terminal

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalSessionManagerTest {
    @Test
    fun naturalExitReleasesTheTransportAndAllowsASecondSession() = runBlocking {
        val first = FakeTerminal(7)
        val next = FakeTerminal(0)
        val transports = listOf(first, next).iterator()
        val manager = TerminalSessionManager { transports.next() }
        try {
            manager.ensureStarted()
            first.exit.complete(Unit)
            val result = withTimeout(3_000) { manager.state.first { it.exitCode == 7 } }

            assertTrue(first.closed.isCompleted)
            assertNull(manager.write(result.generation, "old"))
            manager.ensureStarted()
            assertTrue(manager.state.value.running)
            assertEquals(result.generation + 1, manager.state.value.generation)
        } finally {
            first.exit.complete(Unit)
            next.exit.complete(Unit)
        }
    }

    @Test
    fun delayedExitOfOldShellDoesNotClearReplacementOrDeliverOldInput() = runBlocking {
        val first = FakeTerminal(9)
        val next = FakeTerminal(0)
        val transports = listOf(first, next).iterator()
        val manager = TerminalSessionManager { transports.next() }
        try {
            manager.ensureStarted()
            val firstGeneration = manager.state.value.generation
            withTimeout(3_000) { first.waiting.await() }
            manager.restart()
            val nextGeneration = manager.state.value.generation
            assertTrue(first.stopped.isCompleted)
            assertNull(manager.write(firstGeneration, "old"))

            first.exit.complete(Unit)
            withTimeout(3_000) { first.closed.await() }
            assertEquals(nextGeneration, manager.state.value.generation)
            assertTrue(manager.state.value.running)
            assertEquals(TerminalWriteResult.WRITTEN, withTimeout(3_000) { manager.write(nextGeneration, "new")?.await() })
            assertEquals("new", next.written.await())
        } finally {
            first.exit.complete(Unit)
            next.exit.complete(Unit)
        }
    }

    @Test
    fun partialWriteReceiptStaysWithItsOriginalGenerationAfterRestart() = runBlocking {
        val releaseWrite = CompletableDeferred<Unit>()
        val first = FakeTerminal(9) {
            runBlocking { releaseWrite.await() }
            TerminalWriteResult.UNCONFIRMED
        }
        val next = FakeTerminal(0)
        val transports = listOf(first, next).iterator()
        val manager = TerminalSessionManager { transports.next() }
        try {
            manager.ensureStarted()
            val original = manager.state.value.generation
            val inFlight = requireNotNull(manager.write(original, "same input"))
            withTimeout(3_000) { first.written.await() }
            val queued = requireNotNull(manager.write(original, "queued"))

            manager.restart()
            val replacement = manager.state.value.generation
            releaseWrite.complete(Unit)

            assertEquals(TerminalWriteResult.NOT_WRITTEN, withTimeout(3_000) { queued.await() })
            assertEquals(TerminalWriteResult.UNCONFIRMED, withTimeout(3_000) { inFlight.await() })
            assertNull(manager.write(original, "same input"))
            assertTrue(!next.written.isCompleted)
            assertEquals(TerminalWriteResult.WRITTEN, withTimeout(3_000) { manager.write(replacement, "same input")?.await() })
        } finally {
            releaseWrite.complete(Unit)
            first.exit.complete(Unit)
            next.exit.complete(Unit)
        }
    }

    private class FakeTerminal(
        private val code: Int,
        private val writeResult: () -> TerminalWriteResult = { TerminalWriteResult.WRITTEN },
    ) : TerminalTransport {
        val waiting = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val exit = CompletableDeferred<Unit>()
        val closed = CompletableDeferred<Unit>()
        val written = CompletableDeferred<String>()

        override fun read(buffer: ByteArray, active: () -> Boolean): Int = runBlocking {
            exit.await()
            -1
        }

        override fun write(buffer: ByteArray, active: () -> Boolean): TerminalWriteResult {
            written.complete(buffer.decodeToString())
            return writeResult()
        }

        override fun waitFor(): Int = runBlocking {
            waiting.complete(Unit)
            exit.await()
            code
        }

        override fun stop() {
            stopped.complete(Unit)
        }

        override fun close() {
            closed.complete(Unit)
        }
    }
}
