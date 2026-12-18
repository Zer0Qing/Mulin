package io.zer0.muse.ui.knowledge

import io.zer0.muse.R
import io.zer0.muse.knowledge.domain.KnowledgeJobState
import io.zer0.muse.knowledge.ingest.KnowledgeArchiveImportDetails
import io.zer0.muse.knowledge.ingest.KnowledgeImportResult
import io.zer0.muse.knowledge.ingest.KnowledgeImportTask
import org.junit.Assert.assertEquals
import org.junit.Test

class KnowledgeImportStageTest {
    @Test
    fun activeStageTakesPrecedenceOverAStaleResult() {
        assertEquals(R.string.knowledge_importing, task(KnowledgeJobState.RUNNING).ui106ImportStatus())
        assertEquals(R.string.knowledge_import_cancelling, task(KnowledgeJobState.CANCEL_REQUESTED).ui106ImportStatus())
    }

    @Test
    fun cancellationNamesRetainedFilesWithoutReportingSuccess() {
        val cancelled = task(KnowledgeJobState.CANCELLED)
        val retained = KnowledgeArchiveImportDetails(1, 0, 0, 0, emptyList())
        assertEquals(R.string.knowledge_import_cancelled, cancelled.ui106ImportStatus())
        assertEquals(
            R.string.knowledge_import_stopped_retained,
            cancelled.copy(details = retained).ui106ImportStatus(),
        )
    }

    @Test
    fun completionAndOcrKeepTheirExistingLabels() {
        assertEquals(R.string.knowledge_import_status_available, task(KnowledgeJobState.SUCCEEDED).ui106ImportStatus())
        val needsOcr = task(KnowledgeJobState.FAILED).copy(result = KnowledgeImportResult.NEEDS_OCR)
        assertEquals(R.string.knowledge_import_status_needs_ocr, needsOcr.ui106ImportStatus())
    }

    private fun task(state: KnowledgeJobState) =
        KnowledgeImportTask("import-1", "document.txt", state, KnowledgeImportResult.AVAILABLE)
}
