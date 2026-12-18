package io.zer0.muse.ui.screen

import io.zer0.muse.workspace.WorkspaceManager.FileImportResult
import io.zer0.muse.workspace.WorkspaceManager.ReadResult
import io.zer0.muse.workspace.WorkspaceManager.WorkspaceEntry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WorkspaceFileActionsTest {
    @Test
    fun mixedImportsCountBothOutcomes() {
        val items = listOf(
            FileImportResult.Success("one", 10L),
            FileImportResult.Error("denied"),
            FileImportResult.Success("two", 20L),
            FileImportResult.Error("offline"),
        )
        assertEquals(FileImportSummary(2, 2, "denied"), summarizeFileImports(items))
        assertEquals(FileImportSummary(1, 0, ""), summarizeFileImports(items.take(1)))
        assertEquals(FileImportSummary(0, 1, "offline"), summarizeFileImports(items.takeLast(1)))
    }

    @Test
    fun aLateReadCannotReplaceOrCloseTheCurrentPreview() = runBlocking {
        val first = WorkspaceEntry("a", "a", false, 1L, 1L)
        val second = first.copy(name = "b", relativePath = "b")
        for (late in listOf(ReadResult.Success("A"), ReadResult.Error("offline"))) {
            var current: WorkspaceEntry? = first
            val gate = CompletableDeferred<Unit>()
            val old = async(start = CoroutineStart.UNDISPATCHED) {
                readCurrentPreview(first, { current }) {
                    gate.await()
                    late
                }
            }
            current = second
            val body = readCurrentPreview(second, { current }) { ReadResult.Success("B") }
            assertEquals(ReadResult.Success("B"), body)
            gate.complete(Unit)
            assertNull(old.await())
        }
    }
}
