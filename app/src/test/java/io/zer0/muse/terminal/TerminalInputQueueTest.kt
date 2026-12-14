package io.zer0.muse.terminal

import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TerminalInputQueueTest {
    @Test
    fun orderedInputIsWrittenByOneConsumer() = runBlocking {
        val queue = TerminalInputQueue(capacity = 2)
        val first = requireNotNull(queue.offer("one\n"))
        val second = requireNotNull(queue.offer("第二行\n"))
        assertNull(queue.offer("full\n"))
        val output = mutableListOf<String>()
        val consumer = launch {
            queue.consume {
                output.add(it.decodeToString())
                TerminalWriteResult.WRITTEN
            }
        }
        assertEquals(TerminalWriteResult.WRITTEN, first.await())
        assertEquals(TerminalWriteResult.WRITTEN, second.await())
        queue.stop()
        consumer.join()
        assertEquals(listOf("one\n", "第二行\n"), output)
    }

    @Test
    fun retiringAnInputQueueRejectsPendingInputAndLeavesTheNewQueueIndependent() = runBlocking {
        val old = TerminalInputQueue()
        val pending = requireNotNull(old.offer("old"))
        old.stop()
        assertEquals(TerminalWriteResult.NOT_WRITTEN, pending.await())
        assertNull(old.offer("still old"))

        val replacement = TerminalInputQueue()
        val accepted = requireNotNull(replacement.offer("new"))
        val consumer = launch {
            replacement.consume {
                assertEquals("new", it.decodeToString())
                TerminalWriteResult.WRITTEN
            }
        }
        assertEquals(TerminalWriteResult.WRITTEN, accepted.await())
        replacement.stop()
        consumer.join()
    }

    @Test
    fun anExceptionAfterEnteringTheTransportIsUnconfirmedAndDoesNotRetry() = runBlocking {
        val queue = TerminalInputQueue()
        val receipt = requireNotNull(queue.offer("input\n"))
        val calls = mutableListOf<String>()
        val consumer = launch {
            queue.consume {
                calls += it.decodeToString()
                throw IllegalStateException("fake transport failure")
            }
        }
        assertEquals(TerminalWriteResult.UNCONFIRMED, receipt.await())
        queue.stop()
        consumer.join()
        assertEquals(listOf("input\n"), calls)
    }
}
