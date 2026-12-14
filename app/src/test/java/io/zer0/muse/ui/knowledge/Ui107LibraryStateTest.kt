package io.zer0.muse.ui.knowledge

import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.knowledge.domain.KnowledgeJobState
import io.zer0.muse.knowledge.ingest.KnowledgeArchiveImportDetails
import io.zer0.muse.knowledge.ingest.KnowledgeImportResult
import io.zer0.muse.knowledge.ingest.KnowledgeImportTask
import io.zer0.muse.rag.KnowledgeFolderBrowser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Ui107LibraryStateTest {
    @Test
    fun reopeningDeduplicatesAndBoundsRecentDocuments() {
        val earlier = listOf("one", "two", "three", "four", "five", "six")
        assertEquals(listOf("new", "one", "two", "three", "four", "five"), libraryRecentsAfterOpen(earlier, "new"))
        assertEquals(listOf("five", "one", "two", "three", "four", "six"), libraryRecentsAfterOpen(earlier, "five"))
    }

    @Test
    fun revokingLibraryPreservesOtherFolderBindings() {
        val existing = listOf("lab::week-1", "lab::week-2", "work::public")
        assertEquals(
            listOf("work::public"),
            scopesAfterLibraryAccessChange(existing, "lab", LibraryBindingAction.RevokeLibrary, emptySet()),
        )
        assertEquals(
            emptyList<String>(),
            scopesAfterLibraryAccessChange(existing.take(2), "lab", LibraryBindingAction.RevokeLibrary, emptySet()),
        )
    }

    @Test
    fun revokingLegacyAllModeRetainsOnlyExistingOtherLibraries() {
        assertEquals(
            listOf("work::", "reading::"),
            scopesAfterLibraryAccessChange(
                emptyList(), "lab", LibraryBindingAction.RevokeLibrary, linkedSetOf("lab", "work", "reading"),
            ),
        )
    }

    @Test
    fun overviewDifferentiatesUnreadScansFromFailedImports() {
        val indexed = KnowledgeDocEntity(id = "ready", title = "Indexed", kbId = "library-1", chunkCount = 2)
        val readable = KnowledgeDocEntity(id = "readable", title = "Readable", kbId = "library-1", content = "Text")
        val unrecognized = KnowledgeDocEntity(id = "scan-in-library", title = "Stored scan", kbId = "library-1")
        val hidden = indexed.copy(id = "hidden", isInternal = true)
        val deletedLibrary = indexed.copy(id = "missing", kbId = "missing")
        val tasks = listOf(
            KnowledgeImportTask("scan", "Scan", KnowledgeJobState.FAILED, KnowledgeImportResult.NEEDS_OCR),
            KnowledgeImportTask("error", "Error", KnowledgeJobState.FAILED, KnowledgeImportResult.FAILED),
            KnowledgeImportTask(
                "archive", "Archive", KnowledgeJobState.SUCCEEDED_WITH_WARNINGS, KnowledgeImportResult.PARTIAL,
                KnowledgeArchiveImportDetails(available = 7, partial = 0, needsOcr = 2, failed = 3, problems = emptyList()),
            ),
        )
        assertEquals(LibraryDocumentState.Unrecognized, libraryDocumentState(unrecognized))
        assertEquals(
            LibraryStatusCounts(searchable = 1, readable = 1, unrecognized = 1, importsNeedingRecognition = 3, failedImports = 4),
            libraryStatusCounts(listOf(indexed, readable, unrecognized, hidden, deletedLibrary), tasks, setOf("library-1")),
        )
    }

    @Test
    fun questionScopesDoNotCrossDocumentLibraryOrFolderBoundaries() {
        val base = KnowledgeDocEntity(id = "doc-1", title = "Document", content = "Content", kbId = "library-1")
        val inside = KnowledgeFolderBrowser.withFolderPath(base, "chapter/section")
        val folder = LibraryAskTarget("library-1", "Library", folder = "chapter")
        val document = LibraryAskTarget("library-1", "Document", documentId = "doc-1")
        assertTrue(folder.contains(inside))
        assertTrue(document.contains(inside))
        assertFalse(folder.contains(KnowledgeFolderBrowser.withFolderPath(base, "chapter-2")))
        assertFalse(folder.contains(inside.copy(kbId = "library-2")))
        assertFalse(document.contains(inside.copy(id = "doc-2")))
        assertFalse(document.contains(inside.copy(isInternal = true)))
    }
}
