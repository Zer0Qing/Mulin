package io.zer0.muse.terminal

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalSessionManagerTest {
    private class RecordingListener : TerminalSessionManager.Listener {
        val snapshots = mutableListOf<TerminalSnapshot>()
        val outputs = mutableListOf<String>()

        override fun onSnapshot(attachment: TerminalSessionManager.Attachment, snapshot: TerminalSnapshot) {
            snapshots += snapshot
        }

        override fun onOutput(attachmentId: Long, generation: Long, sequence: Long, bytes: ByteArray) {
            outputs += bytes.decodeToString()
        }
    }

    @Test
    fun naturalExitReleasesTheTransportAndNeedsAnExplicitRestart() = runBlocking {
        val first = FakeTerminal(7)
        val next = FakeTerminal(0)
        val transports = listOf(first, next).iterator()
        val manager = TerminalSessionManager { transports.next() }
        try {
            manager.ensureStarted()
            val attachment = requireNotNull(manager.attach(RecordingListener()))
            first.exit.complete(Unit)
            val result = withTimeout(3_000) { manager.state.first { it.end == TerminalSessionManager.End.EXITED } }

            assertEquals(7, result.exitCode)
            assertTrue(first.closed.isCompleted)
            assertNull(attachment.write("old"))
            // 进程退出后不自动重开，必须先显式重启。
            manager.ensureStarted()
            assertEquals(result.generation, manager.state.value.generation)
            assertFalse(manager.state.value.running)
            assertNull(manager.attach(RecordingListener()))

            manager.restart()
            assertTrue(manager.state.value.running)
            assertEquals(result.generation + 1, manager.state.value.generation)
            assertTrue(manager.attach(RecordingListener()) != null)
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
            val firstAttachment = requireNotNull(manager.attach(RecordingListener()))
            withTimeout(3_000) { first.waiting.await() }
            manager.restart()
            val nextGeneration = manager.state.value.generation
            assertTrue(first.stopped.isCompleted)
            assertNull(firstAttachment.write("old"))

            first.exit.complete(Unit)
            withTimeout(3_000) { first.closed.await() }
            assertEquals(nextGeneration, manager.state.value.generation)
            assertTrue(manager.state.value.running)
            val nextAttachment = requireNotNull(manager.attach(RecordingListener()))
            assertEquals(TerminalWriteResult.WRITTEN, withTimeout(3_000) { nextAttachment.write("new")?.await() })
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
            val originalAttachment = requireNotNull(manager.attach(RecordingListener()))
            val original = manager.state.value.generation
            val inFlight = requireNotNull(originalAttachment.write("same input"))
            withTimeout(3_000) { first.written.await() }
            val queued = requireNotNull(originalAttachment.write("queued"))

            manager.restart()
            val replacement = manager.state.value.generation
            releaseWrite.complete(Unit)

            assertEquals(TerminalWriteResult.NOT_WRITTEN, withTimeout(3_000) { queued.await() })
            assertEquals(TerminalWriteResult.UNCONFIRMED, withTimeout(3_000) { inFlight.await() })
            assertNull(originalAttachment.write("same input"))
            val replacementAttachment = requireNotNull(manager.attach(RecordingListener()))
            assertTrue(!next.written.isCompleted)
            assertEquals(TerminalWriteResult.WRITTEN, withTimeout(3_000) { replacementAttachment.write("same input")?.await() })
            assertEquals(replacement, replacementAttachment.generation)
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
