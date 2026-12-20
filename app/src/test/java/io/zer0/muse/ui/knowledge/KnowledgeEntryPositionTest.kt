package io.zer0.muse.ui.knowledge

import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeEntryPositionTest {
    @Test fun historyCannotPreemptTheFinalMatchOrCauseTwoLandings() {
        val position = KnowledgeEntryPosition()
        assertNull(position.claim(false, true, 21, 12))
        assertNull(position.claim(true, false, 88, 12))
        assertEquals(88, position.claim(true, true, 88, 12))
        assertNull(position.claim(true, true, 89, 12))
        assertEquals(12, KnowledgeEntryPosition().claim(true, true, null, 12))
    }

    @Test fun takeoverBeforeAnyResponseSurvivesReleaseAndSuppressesThePageChange() {
        val position = KnowledgeEntryPosition()
        position.takeOver()
        assertNull(position.claim(false, true, null, 56))
        assertNull(position.claim(true, true, 96, 56))
    }

    @Test fun staleObservationsCannotGrantWriteAccess() {
        val load = KnowledgeDocumentLoad()
        assertFalse(load.writable(0))
        load.receive(0, failed = false)
        assertTrue(load.writable(0))
        load.receive(0, failed = true)
        assertFalse(load.writable(0))
        load.refresh()
        assertFalse(load.writable(load.request))
        load.receive(load.request, failed = false)
        assertTrue(load.writable(load.request))
        assertFalse(load.writable(0))
    }

    @Test fun aRecreatedRowCannotSubmitWhileTheFirstOwnerIsSuspended() = kotlinx.coroutines.runBlocking {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val first = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            PendingDocumentDeletes.run("one") { gate.await() }
        }
        assertTrue(PendingDocumentDeletes.busy("one"))
        var count = 0
        PendingDocumentDeletes.run("one") { count++ }
        assertEquals(0, count)
        PendingDocumentDeletes.run("other") { count++ }
        gate.complete(Unit)
        first.join()
        assertFalse(PendingDocumentDeletes.busy("one"))
        PendingDocumentDeletes.run("one") { count++ }
        assertEquals(2, count)
    }
}
