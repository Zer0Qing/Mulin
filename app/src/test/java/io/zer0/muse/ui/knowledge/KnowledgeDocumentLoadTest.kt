package io.zer0.muse.ui.knowledge

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeDocumentLoadTest {
    @Test fun quickAndSlowQueriesFinishOnFirstValueWithoutClosingTheStream() = runTest {
        val load = KnowledgeDocumentLoad()
        for (duration in listOf(50L, 1500L)) {
            load.refresh()
            val id = load.request
            val close = CompletableDeferred<Unit>()
            launch {
                delay(duration)
                assertTrue(load.receive(id, failed = false))
                close.await()
            }
            delay(duration - 1)
            assertTrue(load.refreshing)
            delay(2)
            assertFalse(load.refreshing)
            close.complete(Unit)
        }
    }

    @Test fun repeatedPullAndLateFailureCannotSettleTheRetry() {
        val load = KnowledgeDocumentLoad()
        load.refresh()
        val rejected = load.request
        load.refresh()
        assertEquals(rejected, load.request)
        assertTrue(load.receive(rejected, failed = true))
        assertTrue(load.failed)
        assertFalse(load.refreshing)
        load.refresh()
        assertFalse(load.receive(rejected, failed = true))
        assertTrue(load.refreshing)
        assertFalse(load.failed)
        assertTrue(load.receive(load.request, failed = false))
        assertFalse(load.refreshing)
    }
}
