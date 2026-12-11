package io.zer0.muse.ui.knowledge

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class KnowledgeArchiveImportWiringTest {

    @Test
    fun libraryPickerUsesTheDurableImporterForArchivesAndOrdinaryFiles() {
        val root = File("src/main/java/io/zer0/muse")
        val screen = root.resolve("ui/knowledge/KnowledgeScreen.kt").readText()
        val importer = root.resolve("knowledge/ingest/KnowledgeImportService.kt").readText()
        val worker = root.resolve("knowledge/jobs/KnowledgeJobWorker.kt").readText()

        assertTrue(screen.contains("imports.enqueue(uri, targetKbId"))
        assertTrue(importer.contains("if (archive == null)"))
        assertTrue(importer.contains("readArchiveFiles("))
        assertTrue(importer.contains("KnowledgeJobWorker.enqueue(context, result.jobId)"))
        assertTrue(worker.contains("get<io.zer0.muse.knowledge.ingest.KnowledgeImportService>().process("))
    }
}
