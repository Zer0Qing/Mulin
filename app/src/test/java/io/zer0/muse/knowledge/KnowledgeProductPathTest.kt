package io.zer0.muse.knowledge

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.RagCitation
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.common.Result
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.knowledge.KnowledgeBaseEntity
import io.zer0.muse.data.knowledge.KnowledgeChunkFtsRow
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.data.knowledge.KnowledgeJobItemEntity
import io.zer0.muse.data.session.MessageFtsManager
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.doc.DocumentParser
import io.zer0.muse.doc.OcrManager
import io.zer0.muse.knowledge.domain.JobStepResult
import io.zer0.muse.knowledge.domain.KnowledgeAvailability
import io.zer0.muse.knowledge.domain.KnowledgeScope
import io.zer0.muse.knowledge.ingest.KnowledgeImportRequest
import io.zer0.muse.knowledge.ingest.KnowledgeImportService
import io.zer0.muse.knowledge.integration.EvidenceSourceState
import io.zer0.muse.knowledge.integration.KnowledgeCitationEvidence
import io.zer0.muse.knowledge.integration.KnowledgeTurnEvidence
import io.zer0.muse.knowledge.integration.citationLocator
import io.zer0.muse.knowledge.integration.citationProof
import io.zer0.muse.knowledge.jobs.JobRunner
import io.zer0.muse.knowledge.jobs.KnowledgeJobEnqueueService
import io.zer0.muse.knowledge.retrieval.KnowledgeDocumentSelection
import io.zer0.muse.knowledge.retrieval.KnowledgeReadAccess
import io.zer0.muse.rag.KnowledgeKeywordFallback
import io.zer0.muse.rag.RagConfig
import io.zer0.muse.rag.RagService
import io.zer0.muse.rag.SessionAttachment
import io.zer0.muse.tools.KnowledgeReadTool
import io.zer0.muse.ui.chat.explicitKnowledgeCitationIndexes
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class KnowledgeProductPathTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var db: MuseDb
    private lateinit var parser: DocumentParser
    private lateinit var imports: KnowledgeImportService
    private lateinit var settings: SettingsRepository

    @Before
    fun setup() {
        db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        MuseDb.rebuildKnowledgeChunkFtsTable(db.openHelper.writableDatabase)
        parser = mockk<DocumentParser>()
        settings = mockk<SettingsRepository>()
        coEvery { settings.getRagConfig() } returns RagConfig()
        imports = KnowledgeImportService(context, db, settings, parser, mockk<OcrManager>(), mockk<RagService>(relaxed = true))
    }

    @After
    fun close() = db.close()

    @Test
    fun selectedOfficialPageNeverReadsDraftAndOldCitationStaysHistorical() = runBlocking {
        prepareLibraries()
        val official = temp.newFile("official-source.pdf")
        val draft = temp.newFile("draft-source.pdf")
        pdf(official, "差旅报销期限为 30 天。出差回来要在期限内交票。")
        pdf(draft, "差旅报销期限为 7 天。出差回来要在期限内交票。")
        assertAvailable(runImport("official", official, "财务 报销指南.pdf", "policy"))
        assertAvailable(runImport("draft", draft, "财务 报销指南.pdf", "draft"))
        val documents = db.knowledgeDocDao()
        val selected = requireNotNull(documents.getLibraryDocument("official"))
        val label = KnowledgeDocumentSelection.label(selected)
        assertEquals(listOf("official"), KnowledgeDocumentSelection.ids(label))
        assertEquals(listOf("official"), KnowledgeDocumentSelection.ids(KnowledgeDocumentSelection.label(selected.copy(title = "新标题"))))
        val scope = KnowledgeReadAccess(KnowledgeScope.Resolved(setOf("official"))).narrowTo(KnowledgeDocumentSelection.ids(label))
        assertTrue(KnowledgeReadTool.executeFromArgs(mapOf("doc_id" to "official"), documents, scope).contains("30 天"))
        assertFalse(KnowledgeReadTool.executeFromArgs(mapOf("doc_id" to "draft"), documents, scope).contains("7 天"))
        val proof = KnowledgeTurnEvidence()
        val approvedRead = requireNotNull(proof.openCall(KnowledgeReadTool.TOOL_NAME, "official-read"))
        val deniedRead = requireNotNull(proof.openCall(KnowledgeReadTool.TOOL_NAME, "draft-read"))
        val approvedText = KnowledgeReadTool.executeFromArgs(mapOf("doc_id" to "official"), documents, scope, approvedRead)
        val deniedText = KnowledgeReadTool.executeFromArgs(mapOf("doc_id" to "draft"), documents, scope, deniedRead)
        approvedRead.finish(approvedText, success = true)
        deniedRead.finish(deniedText, success = false)
        val marker = requireNotNull(Regex("""\[K1000-[a-f0-9]{32}]""").find(approvedText)).value
        assertFalse(deniedText.contains("[K"))
        val readCitation = proof.select("期限是 30 天 $marker [K1001]", listOf(
            UIMessage(role = MessageRole.TOOL, content = approvedText, toolCallId = "official-read"),
            UIMessage(role = MessageRole.TOOL, content = deniedText, toolCallId = "draft-read"),
        )).citations.single().citation
        assertEquals("official", readCitation.docId)
        assertTrue(readCitation.locator.orEmpty().startsWith("chars:1"))
        assertEquals(EvidenceSourceState.AVAILABLE, KnowledgeCitationEvidence(documents, db.knowledgeChunkDao(), db).resolve(readCitation).state)
        val hits = search("差旅报销", scope.docIds.orEmpty().toList())
        assertEquals(setOf("official"), hits.map { it.docId }.toSet())
        val hit = hits.first()
        assertTrue(hit.snippet.contains("30 天"))
        val rewritten = search("出差回来多久必须交票", listOf("official"))
        assertEquals("official", rewritten.firstOrNull()?.docId)
        assertTrue(search("团建在哪天", listOf("official")).isEmpty())
        val row = db.knowledgeChunkDao().getCitationChunks(listOf(hit.chunkId)).single()
        assertEquals("p18s1", row.citationLocator())
        val cite = RagCitation(1, hit.docId, hit.docTitle, hit.chunkId, hit.chunkIndex, hit.snippet, hit.score, "keyword",
            revisionId = row.citationProof(), locator = row.citationLocator())
        val evidence = KnowledgeCitationEvidence(documents, db.knowledgeChunkDao(), db)
        assertEquals(EvidenceSourceState.AVAILABLE, evidence.resolve(cite).state)
        assertEquals(setOf(1), explicitKnowledgeCitationIndexes("期限是 30 天 [K1]，也见网页 [2]。"))
        val replacement = temp.newFile("updated-source.pdf")
        pdf(replacement, "差旅报销期限为 45 天。出差回来要在期限内交票。")
        assertAvailable(runImport("official", replacement, "updated-source.pdf", "policy", selected.updatedAt))
        assertEquals("财务 报销指南.pdf", documents.getLibraryDocument("official")?.title)
        assertTrue(search("差旅报销", listOf("official")).first().snippet.contains("45 天"))
        assertEquals(EvidenceSourceState.SNAPSHOT_ONLY, evidence.resolve(cite).state)
        assertTrue(evidence.resolve(cite).snapshotText.contains("30 天"))
        assertTrue(search("差旅报销", emptyList()).isEmpty())
    }

    @Test
    fun realPdfParserKeepsThePageNumberForSameNamedDocuments() = runBlocking {
        prepareLibraries()
        val importer = KnowledgeImportService(
            context, db, settings, DocumentParser(), mockk<OcrManager>(), mockk<RagService>(relaxed = true),
        )
        val official = pdfFixture("official-page18.pdf")
        val draft = pdfFixture("draft-page18.pdf")
        assertAvailable(runImport("official-real", official, "same name.pdf", "policy", service = importer))
        assertAvailable(runImport("draft-real", draft, "same name.pdf", "draft", service = importer))
        val officialHit = search("business travel reimbursement deadline", listOf("official-real")).first()
        val draftHit = search("business travel reimbursement deadline", listOf("draft-real")).first()
        assertTrue(officialHit.snippet.contains("30 days"))
        assertTrue(draftHit.snippet.contains("7 days"))
        assertEquals(
            "p18s1",
            db.knowledgeChunkDao().getCitationChunks(listOf(officialHit.chunkId)).single().citationLocator(),
        )
    }

    @Test
    fun replacingAnIdenticalPassageAtAnotherPageUpdatesItsLocator() = runBlocking {
        prepareLibraries()
        val source = temp.newFile("first.pdf")
        val replacement = temp.newFile("second.pdf")
        val text = "Business travel reimbursement deadline is 30 days."
        pdf(source, text)
        pdf(replacement, text, page = 19)
        assertAvailable(runImport("moving-page", source, source.name, "policy"))
        val doc = requireNotNull(db.knowledgeDocDao().getLibraryDocument("moving-page"))
        val originalHit = search("reimbursement deadline", listOf(doc.id)).single()
        assertAvailable(runImport(doc.id, replacement, replacement.name, "policy", doc.updatedAt))
        val replacementHit = search("reimbursement deadline", listOf(doc.id)).single()
        assertEquals(doc.id, replacementHit.docId)
        assertTrue(originalHit.chunkId != replacementHit.chunkId)
        assertTrue(db.knowledgeChunkDao().getCitationChunks(listOf(originalHit.chunkId)).isEmpty())
        assertEquals("p19s1", db.knowledgeChunkDao().getCitationChunks(listOf(replacementHit.chunkId)).single().citationLocator())
    }

    @Test
    fun sameUriAloneCannotProveReplacementAndCommittedRelinkSurvivesInterruption() = runBlocking {
        prepareLibraries()
        val source = temp.newFile("same-source.txt").apply { writeText("Original reimbursement deadline") }
        assertAvailable(runImport("relink", source, source.name, "policy"))
        val docs = db.knowledgeDocDao()
        val doc = requireNotNull(docs.getLibraryDocument("relink"))
        val newer = doc.copy(title = "Renamed while import was pending", updatedAt = doc.updatedAt + 1L)
        docs.upsert(newer)
        source.writeText("Changed reimbursement deadline")
        assertTrue(runImport(doc.id, source, source.name, "policy", doc.updatedAt) is JobStepResult.Failed)
        assertEquals(newer, docs.getLibraryDocument(doc.id))

        val replacement = temp.newFile("relinked.txt").apply { writeText(doc.content) }
        val (item, owner) = pendingImport(doc.id, replacement, replacement.name, "policy", newer.updatedAt)
        val runner = JobRunner(db.knowledgeJobDao())
        val interrupted = runCatching {
            runner.run(item.jobItemId) {
                assertAvailable(imports.process(item, owner, this))
                throw CancellationException("Synthetic WorkManager interruption after publication")
            }
        }
        assertTrue(interrupted.exceptionOrNull() is CancellationException)
        val relinked = requireNotNull(docs.getLibraryDocument(doc.id))
        assertEquals(Uri.fromFile(replacement).toString(), relinked.filePath)
        assertTrue(replacement.delete())
        assertAvailable(runner.run(item.jobItemId) { imports.process(item, owner, this) })
        assertEquals(relinked, docs.getLibraryDocument(doc.id))
    }

    private fun pdfFixture(name: String): File = temp.newFile(name).also { file ->
        requireNotNull(javaClass.getResourceAsStream("/knowledge/r0-v1/production/$name")).use { source ->
            file.outputStream().use { target -> source.copyTo(target) }
        }
    }

    @Test
    fun archiveAndOrdinaryPdfAgreeOnOcrAndPartial() = runBlocking {
        prepareLibraries()
        val scan = temp.newFile("scan.pdf")
        every { parser.parsePdfPages(any(), any()) } returns Result.Success(
            DocumentParser.PdfImportText(emptyList(), emptyList(), 18, false, ""),
        )
        val needs = runImport("scan", scan, scan.name, "policy") as JobStepResult.Failed
        assertEquals("NEEDS_OCR", needs.reason)
        val onlyScan = zip("scan-only.zip", "folder/scan.pdf")
        assertEquals("NEEDS_OCR", (runImport("scan-zip", onlyScan, onlyScan.name, "") as JobStepResult.Failed).reason)
        assertNull(db.knowledgeDocDao().getById("scan"))
        assertNull(db.knowledgeBaseDao().getById("kb-import-scan-zip"))

        val large = temp.newFile("partial.pdf")
        every { parser.parsePdfPages(any(), any()) } returns Result.Success(
            DocumentParser.PdfImportText(listOf(DocumentParser.PdfImportPage(18, "第 18 页已读取。")), emptyList(), 201, true, ""),
        )
        assertEquals(KnowledgeAvailability.PARTIAL_READY, (runImport("partial", large, large.name, "policy") as JobStepResult.Succeeded).availability)
        val archive = zip("partial.zip", "folder/partial.pdf")
        assertEquals(KnowledgeAvailability.PARTIAL_READY, (runImport("partial-zip", archive, archive.name, "") as JobStepResult.Succeeded).availability)
        assertNotNull(db.knowledgeDocDao().getLibraryDocument("partial-zip-0"))
    }

    @Test
    fun indexedTailWinsWithinScopeAndFailedPublicationLeavesPriorVersion() = runBlocking {
        prepareLibraries()
        val long = temp.newFile("long.txt")
        long.writeText("Filler text.\n".repeat(52_000) + "unique reimbursement horizon appears here.")
        assertAvailable(runImport("long", long, long.name, "policy"))
        val doc = requireNotNull(db.knowledgeDocDao().getLibraryDocument("long"))
        assertFalse(doc.content.contains("unique reimbursement"))
        assertTrue(search("reimbursement horizon", listOf("long")).first().snippet.contains("unique reimbursement"))
        val privateId = SessionAttachment.DOC_ID_PREFIX + "isolated"
        db.knowledgeDocDao().upsert(KnowledgeDocEntity(privateId, "private note", fileType = SessionAttachment.FILE_TYPE))
        db.knowledgeChunkFtsDao().insertAll(listOf(KnowledgeChunkFtsRow("private-chunk", privateId, MessageFtsManager.toNgram("reimbursement horizon"))))
        assertFalse(search("reimbursement horizon", null).any { it.docId == privateId })

        val changes = temp.newFile("replacement.txt").apply { writeText("later revision") }
        db.openHelper.writableDatabase.execSQL("DROP TABLE knowledge_chunks_fts")
        assertTrue(runImport("long", changes, changes.name, "policy", doc.updatedAt) is JobStepResult.Failed)
        assertEquals(doc.contentHash, db.knowledgeDocDao().getLibraryDocument("long")?.contentHash)
        MuseDb.rebuildKnowledgeChunkFtsTable(db.openHelper.writableDatabase)
        assertTrue(search("reimbursement horizon", listOf("long")).first().snippet.contains("unique reimbursement"))
    }

    private suspend fun prepareLibraries() {
        db.knowledgeBaseDao().upsert(KnowledgeBaseEntity("policy", "正式"))
        db.knowledgeBaseDao().upsert(KnowledgeBaseEntity("draft", "草稿"))
    }

    private fun pdf(file: File, text: String, page: Int = 18) {
        val uri = Uri.fromFile(file)
        every { parser.parsePdfPages(eq(uri), any()) } returns Result.Success(
            DocumentParser.PdfImportText(listOf(DocumentParser.PdfImportPage(page, text)), emptyList(), page, false, ""),
        )
    }

    private fun zip(name: String, entryPath: String): File = temp.newFile(name).also { file ->
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry(entryPath))
            zip.write("synthetic parser input".toByteArray())
            zip.closeEntry()
        }
    }

    private suspend fun runImport(
        docId: String,
        file: File,
        title: String,
        library: String,
        expectedUpdatedAt: Long? = null,
        service: KnowledgeImportService = imports,
    ): JobStepResult {
        val (item, owner) = pendingImport(docId, file, title, library, expectedUpdatedAt)
        return JobRunner(db.knowledgeJobDao()).run(item.jobItemId) { service.process(item, owner, this) }
    }

    private suspend fun pendingImport(
        docId: String,
        file: File,
        title: String,
        library: String,
        expectedUpdatedAt: Long?,
    ): Pair<KnowledgeJobItemEntity, String> {
        val uri = Uri.fromFile(file)
        // The Android file URI contains a leading slash before the Windows drive.
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) { file.inputStream() }
        val owner = AppJson.encodeToString(
            KnowledgeImportRequest.serializer(),
            KnowledgeImportRequest(uri.toString(), title, library, "", expectedUpdatedAt),
        )
        val job = KnowledgeJobEnqueueService(db).enqueueReindex(KnowledgeImportService.OWNER_TYPE, owner, listOf(docId))
        return requireNotNull(db.knowledgeJobDao().getJobItem(job.itemIds.single())) to owner
    }

    private suspend fun search(query: String, ids: List<String>?): List<io.zer0.muse.rag.KeywordFallbackResult> {
        val started = System.nanoTime()
        val hits = KnowledgeKeywordFallback.search(
            query, 5, ids, null, KnowledgeKeywordFallback.SearchDaos(db.knowledgeDocDao(), db.knowledgeChunkDao(), db.knowledgeChunkFtsDao()),
        )
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        println("Synthetic query [$query] returned ${hits.size} passage(s) in ${elapsedMs}ms: ${hits.map { it.docId to it.score }}")
        return hits
    }

    private fun assertAvailable(result: JobStepResult) {
        check(result is JobStepResult.Succeeded) { "Import did not publish: $result" }
        assertEquals(KnowledgeAvailability.KEYWORD_READY, result.availability)
    }
}
