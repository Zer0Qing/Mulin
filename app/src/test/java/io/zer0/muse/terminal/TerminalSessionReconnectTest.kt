package io.zer0.muse.terminal

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 终端观察者、有界快照、输入权与停止/退出语义的回归。
 */
class TerminalSessionReconnectTest {
    @Test
    fun leavingOnlyDetachesAndReconnectGetsABoundedSnapshotBeforeIncrements() = runBlocking {
        val terminal = ScriptedTerminal()
        val manager = TerminalSessionManager { terminal }
        val firstListener = RecordingListener()
        val secondListener = RecordingListener()
        try {
            manager.ensureStarted()
            val first = requireNotNull(manager.attach(firstListener))
            val generation = first.generation
            terminal.emit("alpha-")
            firstListener.awaitOutput("alpha-", first.id)

            // 离开查看:只 detach 观察者,进程继续运行,旧观察者失去输入权。
            first.detach()
            assertTrue(manager.state.value.running)
            assertFalse(terminal.stopped.isCompleted)
            assertNull(first.write("after-detach\n"))

            // 离开期间输出继续进入有界缓冲。
            terminal.emit("x".repeat(40_000))
            var reattached: TerminalSessionManager.Attachment? = null
            val deadline = System.currentTimeMillis() + 3_000
            while (System.currentTimeMillis() < deadline) {
                reattached?.detach()
                reattached = manager.attach(secondListener)
                val snapshot = reattached?.snapshot
                if (snapshot != null && snapshot.truncated &&
                    snapshot.bytes.size == TerminalSessionManager.SNAPSHOT_LIMIT_BYTES &&
                    snapshot.bytes.all { it == 'x'.code.toByte() }
                ) break
                delay(10)
            }
            val second = requireNotNull(reattached)
            assertEquals(generation, second.generation)
            assertEquals(TerminalSessionManager.SNAPSHOT_LIMIT_BYTES, second.snapshot.bytes.size)
            assertTrue(second.snapshot.truncated)
            assertTrue(second.snapshot.bytes.all { it == 'x'.code.toByte() })
            val snapshotSequence = second.snapshot.sequence

            // 重连后先收到快照,再收到快照之后的增量;快照不包含稍后才产生的输出。
            terminal.emit("omega")
            val omega = secondListener.awaitOutput("omega", second.id)
            assertTrue(omega.sequence > snapshotSequence)
            val events = secondListener.eventsFor(second.id)
            assertTrue(events.first() is RecordingListener.SnapshotEvent)
            assertTrue(events.filterIsInstance<RecordingListener.OutputEvent>().all { it.sequence > snapshotSequence })
        } finally {
            terminal.finish()
        }
    }

    @Test
    fun aSupersededObserverCannotWriteDetachOrHijackTheNewObserver() = runBlocking {
        val terminal = ScriptedTerminal()
        val manager = TerminalSessionManager { terminal }
        val oldListener = RecordingListener()
        val newListener = RecordingListener()
        try {
            manager.ensureStarted()
            val old = requireNotNull(manager.attach(oldListener))
            assertEquals(TerminalWriteResult.WRITTEN, withTimeout(3_000) { requireNotNull(old.write("old\n")).await() })

            val fresh = requireNotNull(manager.attach(newListener))
            assertNull(old.write("stolen\n"))
            assertFalse(old.interrupt())
            old.detach() // 旧观察者挂断不能把新观察者一起摘掉
            assertNull(old.write("still-old\n"))

            assertEquals(TerminalWriteResult.WRITTEN, withTimeout(3_000) { requireNotNull(fresh.write("new\n")).await() })
            terminal.emit("after")
            newListener.awaitOutput("after", fresh.id)
            assertTrue(oldListener.outputs.none { it.text.contains("after") })
            assertEquals(listOf("old\n", "new\n"), terminal.drainWrites())
        } finally {
            terminal.finish()
        }
    }

    @Test
    fun detachingRevokesQueuedInputAndReconnectNeverReplaysIt() = runBlocking {
        val terminal = ScriptedTerminal()
        val gate = CompletableDeferred<Unit>()
        terminal.gateWrites(gate)
        val manager = TerminalSessionManager { terminal }
        try {
            manager.ensureStarted()
            val first = requireNotNull(manager.attach(RecordingListener()))
            val inFlight = requireNotNull(first.write("in-flight\n"))
            withTimeout(3_000) { terminal.writeStarted.await() }
            val queued = requireNotNull(first.write("queued\n"))

            first.detach()
            assertEquals(TerminalWriteResult.NOT_WRITTEN, withTimeout(3_000) { queued.await() })
            gate.complete(Unit)
            // 已经交给 transport 的那一条保留自己的结果,不撤回也不重试。
            assertEquals(TerminalWriteResult.WRITTEN, withTimeout(3_000) { inFlight.await() })

            val second = requireNotNull(manager.attach(RecordingListener()))
            assertEquals(TerminalWriteResult.WRITTEN, withTimeout(3_000) { requireNotNull(second.write("next\n")).await() })
            assertEquals(listOf("in-flight\n", "next\n"), terminal.drainWrites())
        } finally {
            gate.complete(Unit)
            terminal.finish()
        }
    }

    @Test
    fun stoppingTheProcessIsExplicitAndDoesNotAutoReopenOrReplayOldInput() = runBlocking {
        val first = ScriptedTerminal()
        val second = ScriptedTerminal()
        val queue = java.util.ArrayDeque<ScriptedTerminal>().apply {
            addLast(first)
            addLast(second)
        }
        var opens = 0
        val manager = TerminalSessionManager {
            opens++
            queue.removeFirst()
        }
        try {
            manager.ensureStarted()
            val old = requireNotNull(manager.attach(RecordingListener()))
            assertEquals(TerminalWriteResult.WRITTEN, withTimeout(3_000) { requireNotNull(old.write("echo keep\n")).await() })

            assertTrue(manager.stop())
            assertEquals(TerminalSessionManager.End.STOPPED_BY_USER, manager.state.value.end)
            assertNull(manager.state.value.exitCode)
            assertFalse(manager.state.value.running)
            assertNull(old.write("echo again\n"))

            manager.ensureStarted()
            assertEquals(1, opens)
            assertEquals(TerminalSessionManager.End.STOPPED_BY_USER, manager.state.value.end)

            manager.restart()
            assertEquals(2, opens)
            assertEquals(2L, manager.state.value.generation)
            assertTrue(manager.state.value.running)
            val fresh = requireNotNull(manager.attach(RecordingListener()))
            assertEquals(TerminalWriteResult.WRITTEN, withTimeout(3_000) { requireNotNull(fresh.write("echo fresh\n")).await() })
            assertEquals(listOf("echo fresh\n"), second.drainWrites())
            assertTrue(first.drainWrites().none { it.contains("again") })
        } finally {
            first.finish()
            second.finish()
        }
    }

    @Test
    fun unknownExitIsReportedAndNeverAutoRestartsOrReplays() = runBlocking {
        val terminal = ScriptedTerminal(exitFailure = IllegalStateException("synthetic wait failure"))
        var opens = 0
        val manager = TerminalSessionManager {
            opens++
            terminal
        }
        val listener = RecordingListener()
        try {
            manager.ensureStarted()
            val attachment = requireNotNull(manager.attach(listener))
            terminal.finish()
            val state = withTimeout(3_000) { manager.state.first { it.end != null } }
            assertEquals(TerminalSessionManager.End.EXIT_UNKNOWN, state.end)
            assertNull(state.exitCode)
            assertFalse(state.running)

            manager.ensureStarted()
            assertEquals(1, opens)
            assertEquals(TerminalSessionManager.End.EXIT_UNKNOWN, manager.state.value.end)
            assertNull(manager.attach(listener))
            assertNull(attachment.write("not-replayed\n"))
        } finally {
            terminal.finish()
        }
    }

    @Test
    fun failedStartIsTerminalUntilExplicitRestart() = runBlocking {
        val terminal = ScriptedTerminal()
        var opens = 0
        val manager = TerminalSessionManager {
            opens++
            if (opens == 1) throw IllegalStateException("synthetic launch failure")
            terminal
        }
        try {
            manager.ensureStarted()
            assertEquals(TerminalSessionManager.End.START_FAILED, manager.state.value.end)
            assertNull(manager.attach(RecordingListener()))
            manager.ensureStarted()
            assertEquals(1, opens)

            manager.restart()
            assertEquals(2, opens)
            assertTrue(manager.state.value.running)
            assertEquals(2L, manager.state.value.generation)
            assertTrue(manager.attach(RecordingListener()) != null)
        } finally {
            terminal.finish()
        }
    }

    @Test
    fun snapshotKeepsOnlyTheBoundedTailAndDoesNotStartInsideUtf8() {
        val buffer = TerminalOutputBuffer(capacity = 8)
        buffer.append("12345678".toByteArray(Charsets.UTF_8))
        buffer.append("中文".toByteArray(Charsets.UTF_8))
        val snapshot = buffer.snapshot(generation = 4, maxBytes = 5)
        assertEquals("文", snapshot.bytes.toString(Charsets.UTF_8))
        assertTrue(snapshot.truncated)
        assertEquals(4L, snapshot.generation)
        assertEquals(14L, snapshot.sequence)
    }

    private class RecordingListener : TerminalSessionManager.Listener {
        sealed interface Event {
            val attachmentId: Long
        }

        data class SnapshotEvent(override val attachmentId: Long, val snapshot: TerminalSnapshot) : Event

        data class OutputEvent(
            override val attachmentId: Long,
            val generation: Long,
            val sequence: Long,
            val text: String,
        ) : Event

        val events = CopyOnWriteArrayList<Event>()
        val outputs: List<OutputEvent> get() = events.filterIsInstance<OutputEvent>()

        override fun onSnapshot(attachment: TerminalSessionManager.Attachment, snapshot: TerminalSnapshot) {
            events += SnapshotEvent(attachment.id, snapshot)
        }

        override fun onOutput(attachmentId: Long, generation: Long, sequence: Long, bytes: ByteArray) {
            events += OutputEvent(attachmentId, generation, sequence, bytes.decodeToString())
        }

        fun eventsFor(attachmentId: Long): List<Event> = events.filter { it.attachmentId == attachmentId }

        suspend fun awaitOutput(text: String, attachmentId: Long): OutputEvent {
            val deadline = System.currentTimeMillis() + 3_000
            while (System.currentTimeMillis() < deadline) {
                outputs.firstOrNull { it.attachmentId == attachmentId && it.text.contains(text) }?.let { return it }
                delay(5)
            }
            error("Timed out waiting for output: $text")
        }
    }

    private class ScriptedTerminal(
        private val exitCode: Int = 0,
        private val exitFailure: Throwable? = null,
    ) : TerminalTransport {
        private val chunks = LinkedBlockingQueue<ByteArray>()
        private val writes = LinkedBlockingQueue<String>()
        private val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        val exit = CompletableDeferred<Unit>()
        val waiting = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val closed = CompletableDeferred<Unit>()
        val writeStarted = CompletableDeferred<Unit>()

        @Volatile
        private var writeGate: CompletableDeferred<Unit>? = null

        fun emit(text: String) {
            chunks.put(text.toByteArray(Charsets.UTF_8))
        }

        fun gateWrites(gate: CompletableDeferred<Unit>) {
            writeGate = gate
        }

        fun finish() {
            finished.set(true)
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
                if (finished.get() || stopped.isCompleted || exit.isCompleted) return -1
                if (!active()) return -1
            }
        }

        override fun write(buffer: ByteArray, active: () -> Boolean): TerminalWriteResult {
            val gate = writeGate
            if (gate != null) {
                writeStarted.complete(Unit)
                runBlocking { gate.await() }
            }
            if (stopped.isCompleted) return TerminalWriteResult.NOT_WRITTEN
            writes.put(buffer.decodeToString())
            return TerminalWriteResult.WRITTEN
        }

        override fun waitFor(): Int {
            waiting.complete(Unit)
            runBlocking { exit.await() }
            exitFailure?.let { throw it }
            return exitCode
        }

        override fun stop() {
            stopped.complete(Unit)
            exit.complete(Unit)
        }

        override fun close() {
            closed.complete(Unit)
        }
    }
}
