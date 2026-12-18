package io.zer0.muse.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking

/** H85：离开查看不等于停掉程序；观察端退出、远端崩溃、输出截断分别呈现，且旧输入不补发。 */
class TerminalReconnectStatusTest {

    @Test
    fun detachedRunningIsDistinctFromExitedCrashedAndStopped() {
        val running = TerminalSessionManager.State(generation = 1, running = true)
        val exited = running.copy(running = false, exitCode = 0, end = TerminalSessionManager.End.EXITED)
        val crashed = running.copy(running = false, end = TerminalSessionManager.End.EXIT_UNKNOWN)
        val stopped = running.copy(running = false, end = TerminalSessionManager.End.STOPPED_BY_USER)
        val detached = TerminalSnapshot(
            generation = 1,
            bytes = ByteArray(0),
            sequence = 10,
            truncated = false,
            unreadBytes = 10,
            detachedSince = 5_000L,
            lastOutputAt = 4_900L,
        )

        assertEquals(
            TerminalObservationState.DETACHED_RUNNING,
            TerminalReconnectSummary.from(running, detached).observation,
        )
        assertEquals(
            TerminalObservationState.EXITED,
            TerminalReconnectSummary.from(exited, detached).observation,
        )
        assertEquals(
            TerminalObservationState.CRASHED_UNKNOWN,
            TerminalReconnectSummary.from(crashed, detached).observation,
        )
        assertEquals(
            TerminalObservationState.STOPPED_BY_USER,
            TerminalReconnectSummary.from(stopped, detached).observation,
        )
        val status = TerminalReconnectSummary.from(running, detached)
        assertEquals(10L, status.unreadBytes)
        assertEquals(4_900L, status.lastOutputAt)
        assertFalse(status.acceptsInput)
        val attached = TerminalSnapshot(1L, ByteArray(0), 10L, false, lastOutputAt = 4_900L)
        assertTrue(TerminalReconnectSummary.from(running, attached).acceptsInput)
        val restarted = TerminalReconnectSummary.from(running.copy(generation = 2), detached)
        assertEquals(0L, restarted.lastOutputAt)
        assertEquals(0L, restarted.unreadBytes)
        assertFalse(restarted.acceptsInput)
    }

    @Test
    fun truncatedOutputIsItsOwnStateAndKeepsExitCodeOnNormalExit() {
        val running = TerminalSessionManager.State(generation = 2, running = true, lastOutputAt = 9L)
        val truncated = TerminalSnapshot(
            generation = 2,
            bytes = ByteArray(3),
            sequence = 100,
            truncated = true,
            unreadBytes = 100,
            detachedSince = 1L,
            lastOutputAt = 9L,
        )
        val status = TerminalReconnectSummary.from(running, truncated)
        assertEquals(TerminalObservationState.OUTPUT_TRUNCATED, status.observation)
        assertTrue(status.truncated)

        val exited = running.copy(running = false, exitCode = 7, end = TerminalSessionManager.End.EXITED)
        val done = TerminalReconnectSummary.from(exited, truncated)
        assertEquals(7, done.exitCode)
        assertFalse(done.acceptsInput)
    }

    @Test
    fun leavingViewKeepsProcessRunningAndReconnectReportsUnreadBytes() = runBlocking {
        val terminal = ScriptedTerminal()
        val manager = TerminalSessionManager { terminal }
        val first = RecordingListener()
        val second = RecordingListener()
        try {
            manager.ensureStarted()
            val attached = requireNotNull(manager.attach(first))
            terminal.emit("before")
            first.awaitOutput("before", attached.id)

            attached.detach()
            assertTrue(manager.state.value.running)
            assertFalse(terminal.stopped.isCompleted)
            terminal.emit("away-1")
            terminal.emit("away-2")

            var fresh: TerminalSessionManager.Attachment? = null
            val deadline = System.currentTimeMillis() + 3_000
            while (System.currentTimeMillis() < deadline) {
                val candidate = manager.attach(second)
                if (candidate != null && candidate.snapshot.unreadBytes > 0 && candidate.snapshot.bytes.isNotEmpty()) {
                    fresh = candidate
                    break
                }
                kotlinx.coroutines.delay(10)
            }
            val attachedAgain = requireNotNull(fresh)
            assertTrue(attachedAgain.snapshot.unreadBytes > 0L)
            assertTrue(attachedAgain.snapshot.bytes.isNotEmpty())
            assertTrue(manager.state.value.running)

            // 旧观察者离开后不能再写；重新 attach 后旧输入不补发。
            assertEquals(null, attached.write("stale\n"))
            assertEquals(TerminalWriteResult.WRITTEN, requireNotNull(attachedAgain.write("new\n")).await())
            assertEquals(listOf("new\n"), terminal.drainWrites())
        } finally {
            terminal.finish()
        }
    }

    private class RecordingListener : TerminalSessionManager.Listener {
        val outputs = java.util.concurrent.CopyOnWriteArrayList<String>()
        override fun onSnapshot(attachment: TerminalSessionManager.Attachment, snapshot: TerminalSnapshot) = Unit
        override fun onOutput(attachmentId: Long, generation: Long, sequence: Long, bytes: ByteArray) {
            outputs += bytes.decodeToString()
        }

        suspend fun awaitOutput(text: String, attachmentId: Long) {
            val deadline = System.currentTimeMillis() + 3_000
            while (System.currentTimeMillis() < deadline) {
                if (outputs.any { it.contains(text) }) return
                kotlinx.coroutines.delay(5)
            }
            error("Timed out waiting for output: $text")
        }
    }

    private class ScriptedTerminal : TerminalTransport {
        private val chunks = LinkedBlockingQueue<ByteArray>()
        private val writes = LinkedBlockingQueue<String>()
        private val exit = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()

        fun emit(text: String) {
            chunks.put(text.toByteArray(Charsets.UTF_8))
        }

        fun finish() {
            exit.complete(Unit)
        }

        fun drainWrites(): List<String> = buildList {
            while (true) {
                val next = writes.poll() ?: break
                add(next)
            }
        }

        override fun read(buffer: ByteArray, active: () -> Boolean): Int {
            while (true) {
                val next = chunks.poll(10, TimeUnit.MILLISECONDS)
                if (next != null) {
                    val count = minOf(next.size, buffer.size)
                    next.copyInto(buffer, 0, 0, count)
                    if (count < next.size) chunks.put(next.copyOfRange(count, next.size))
                    return count
                }
                if (stopped.isCompleted || exit.isCompleted) return -1
                if (!active()) return -1
            }
        }

        override fun write(buffer: ByteArray, active: () -> Boolean): TerminalWriteResult {
            if (stopped.isCompleted) return TerminalWriteResult.NOT_WRITTEN
            writes.put(buffer.decodeToString())
            return TerminalWriteResult.WRITTEN
        }

        override fun waitFor(): Int {
            runBlocking { exit.await() }
            return 0
        }

        override fun stop() {
            stopped.complete(Unit)
            exit.complete(Unit)
        }

        override fun close() = Unit
    }
}
