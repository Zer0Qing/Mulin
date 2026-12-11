package io.zer0.muse.terminal

import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalInputQueueTest {
    @Test
    fun orderedInputIsWrittenByOneConsumer() = runBlocking {
        val queue = TerminalInputQueue(capacity = 2)
        val first = requireNotNull(queue.offer("one\n"))
        val second = requireNotNull(queue.offer("two\n"))
        assertNull(queue.offer("full\n"))
        val output = mutableListOf<String>()
        val consumer = launch { queue.consume { output.add(it.decodeToString()) } }
        assertTrue(first.await())
        assertTrue(second.await())
        queue.stop()
        consumer.join()
        assertEquals(listOf("one\n", "two\n"), output)
    }

    @Test
    fun retiringAnInputQueueRejectsPendingInputAndLeavesTheNewQueueIndependent() = runBlocking {
        val old = TerminalInputQueue()
        val pending = requireNotNull(old.offer("old"))
        old.stop()
        assertFalse(pending.await())
        assertNull(old.offer("still old"))

        val replacement = TerminalInputQueue()
        val accepted = requireNotNull(replacement.offer("new"))
        val consumer = launch { replacement.consume { it.decodeToString() == "new" } }
        assertTrue(accepted.await())
        replacement.stop()
        consumer.join()
    }
}
