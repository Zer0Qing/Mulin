package io.zer0.muse.ui.chat

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ChatDraftAttachmentPreflightTest {
    @Test
    fun legacyReferencesAreSkippedAndSamePathIsCheckedOnce() = runTest {
        val file = document("attachments/test.txt")
        val checked = mutableListOf<String>()
        assertTrue(
            draftAttachmentsAreReadable(listOf(document(null), file, file.copy(name = "second"))) {
                checked += it.path
                it.sizeBytes == 0L
            },
        )
        assertEquals(listOf("attachments/test.txt"), checked)
    }

    @Test
    fun anUnavailableFileCanBeRetriedWithTheOriginalDraft() = runTest {
        val draft = listOf(document("attachments/test.txt"))
        var available = false
        val probe: suspend (io.zer0.muse.data.artifact.WorkspaceFileArtifact) -> Boolean = { available }
        assertFalse(draftAttachmentsAreReadable(draft, probe))
        assertEquals("body", draft.single().content)
        available = true
        assertTrue(draftAttachmentsAreReadable(draft, probe))
    }

    @Test
    fun cancellationDoesNotReportAnUnavailableFile() = runTest {
        try {
            draftAttachmentsAreReadable(listOf(document("attachments/test.txt"))) {
                throw CancellationException("cancelled")
            }
            fail("Cancellation must propagate")
        } catch (cancelled: CancellationException) {
            assertEquals("cancelled", cancelled.message)
        }
    }

    private fun document(path: String?) = PendingDocument("test.txt", "body", 0, workspacePath = path)
}
