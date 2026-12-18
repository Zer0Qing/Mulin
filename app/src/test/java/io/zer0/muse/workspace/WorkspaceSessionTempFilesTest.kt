package io.zer0.muse.workspace

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WorkspaceSessionTempFilesTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun leavingSessionRetiresOnlyItsCopiesAndKeepsLiveReadersPinned() = runBlocking<Unit> {
        val cache = temp.newFolder()
        val permanent = File(cache, "permanent.txt").apply { writeText("keep") }
        val service = WorkspaceSessionTempFiles(cache)
        val opened = CompletableDeferred<File>()
        val releaseReader = CompletableDeferred<Unit>()
        val job = async {
            service.use("assistant-a", "old", "resource", "pdf") { file, current ->
                file.writeText("fixture temp")
                opened.complete(file)
                releaseReader.await()
                assertFalse(current())
                assertEquals("fixture temp", file.readText())
                "stale result"
            }
        }
        val oldCopy = opened.await()
        checkNotNull(service.detach("old")).invoke()
        assertTrue(oldCopy.isFile)
        val otherResult = service.use("assistant-b", "new", "resource", "pdf") { file, current ->
            assertTrue(current())
            assertTrue(file.path != oldCopy.path)
            "new result"
        }
        assertEquals("new result", otherResult)
        releaseReader.complete(Unit)
        assertNull(job.await())
        assertFalse(oldCopy.exists())
        assertEquals("keep", permanent.readText())
    }

    @Test
    fun leaseRejectsOtherAssistantAndSession() = runBlocking<Unit> {
        val paths = mutableListOf<String>()
        val registry = SessionTempFileMaterializer(deletePhysicalFile = { paths.add(it) })
        val lease = registry.materialize("owner", "chat", "resource", "private-copy")
        assertNull(registry.withLease(lease.leaseId, "other", "chat") { "wrong owner" })
        assertNull(registry.withLease(lease.leaseId, "owner", "other") { "wrong session" })
        assertEquals("ok", registry.withLease(lease.leaseId, "owner", "chat") { "ok" })
        registry.releaseLease(lease.leaseId)
        assertEquals(listOf("private-copy"), paths)
        assertNull(registry.withLease(lease.leaseId, "owner", "chat") { "already released" })
    }
}
