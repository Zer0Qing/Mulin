package io.zer0.muse.knowledge

import android.content.Context
import androidx.core.net.toUri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.RagCitation
import io.zer0.common.AppJson
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.knowledge.KnowledgeChunkEntity
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.data.knowledge.KnowledgeV2DocEntity
import io.zer0.muse.data.knowledge.KnowledgeV2RevisionEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.knowledge.index.GenerationPublisher
import io.zer0.muse.knowledge.ingest.KnowledgeOriginalDocumentSource
import io.zer0.muse.knowledge.ingest.LocatedChunk
import io.zer0.muse.knowledge.ingest.ParseCoverage
import io.zer0.muse.knowledge.ingest.ParsedBlock
import io.zer0.muse.knowledge.integration.EvidenceSourceState
import io.zer0.muse.knowledge.integration.citationProof
import io.zer0.muse.knowledge.storage.KnowledgeContentStore
import io.zer0.muse.rag.KNOWLEDGE_DOCUMENT_PREVIEW_CHARS
import io.zer0.muse.rag.KnowledgeDocumentChanged
import io.zer0.muse.rag.KnowledgeIndexIssue
import io.zer0.muse.rag.KnowledgeSourceChanged
import io.zer0.muse.rag.RagConfig
import io.zer0.muse.rag.RagService
import io.zer0.muse.ui.knowledge.KnowledgeParsedArtifact
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class KnowledgeIndexPublicationDeviceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val config = RagConfig(chunkSize = 4000, chunkOverlap = 100, markdownAware = false, chunkByToken = false)
    private lateinit var database: MuseDb
    private lateinit var directory: File
    private lateinit var rag: RagService
    private val docs get() = database.knowledgeDocDao()
    private val chunks get() = database.knowledgeChunkDao()
    private val fts get() = database.knowledgeChunkFtsDao()

    @Before
    fun setup() {
        directory = File(context.cacheDir, "knowledge-index-test-${UUID.randomUUID()}").also { check(it.mkdirs()) }
        database = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        database.openHelper.writableDatabase.execSQL(
            "CREATE VIRTUAL TABLE knowledge_chunks_fts USING fts4(chunkId, doc_id, text_content)",
        )
        val koin = GlobalContext.get()
        val source = KnowledgeOriginalDocumentSource(context, koin.get(), koin.get())
        rag = RagService(
            chunkDao = chunks,
            docDao = docs,
            ftsDao = fts,
            docTitleProvider = { docs.getDocTitles().associate { it.id to it.title } },
            embeddingService = koin.get(),
            reindexStagingDirectory = directory,
            indexFile = File(directory, "vectors.bin"),
            knowledgeDb = database,
            originalDocumentSource = source::read,
        )
    }

    @After
    fun tearDown() {
        database.close()
        directory.deleteRecursively()
    }

    @Test
    fun reusedChunkIdWithChangedTextOrPositionCanOnlyShowTheSavedQuote() = runBlocking {
        val doc = KnowledgeDocEntity(id = "legacy-source", title = "Previous title", fileType = "txt")
        docs.upsert(doc)
        val chunk = KnowledgeChunkEntity(
            id = "chunk-legacy-source-0",
            docId = doc.id,
            content = "Published quote and surrounding details.",
            metadataJson = """{"locator":"p3s2"}""",
        )
        chunks.insertAll(listOf(chunk))
        val proof = chunks.getCitationChunks(listOf(chunk.id)).single().citationProof()
        val citation = RagCitation(1, doc.id, doc.title, chunk.id, 0, "Published quote", 1f, "vector", revisionId = proof, locator = "p3s2")
        docs.upsert(doc.copy(title = "Renamed source", metadataJson = """{"folderPath":"Archive"}"""))
        val available = rag.resolveCitationSource(citation)
        assertEquals(EvidenceSourceState.AVAILABLE, available.state)
        assertEquals("Renamed source", available.docTitle)
        assertEquals(chunk.content, available.sourceText)
        assertEquals(EvidenceSourceState.LEGACY_CITATION, rag.resolveCitationSource(citation.copy(revisionId = null)).state)

        chunks.insertAll(listOf(chunk.copy(metadataJson = """{"locator":"p4s2"}""")))
        assertNull(rag.resolveCitationSource(citation).sourceText)
        chunks.insertAll(listOf(chunk.copy(content = "Published quote followed by edited details.")))
        val outdated = rag.resolveCitationSource(citation)
        assertEquals(EvidenceSourceState.SNAPSHOT_ONLY, outdated.state)
        assertEquals(citation.snippet, outdated.snapshotText)
        assertFalse(outdated.canOpenDocument)
        docs.delete(doc.id)
        assertEquals(EvidenceSourceState.DOC_DELETED, rag.resolveCitationSource(citation).state)
    }

    @Test
    fun versionedCitationReadsOnlyTheExactActiveChunkAndNeverAnAttachment() = runBlocking {
        val id = "versioned-source"
        val revisionId = "revision-1"
        database.knowledgeV2Dao().insertDoc(KnowledgeV2DocEntity(id, "UserLibrary", "default", currentRevisionId = revisionId))
        val publisher = GenerationPublisher(database.knowledgeJobDao())
        val passage = "Approved route includes the north stair."
        val generation = publisher.stageGeneration(id, revisionId, listOf(LocatedChunk(passage, "p5s2", "paragraph")))
        val hash = KnowledgeContentStore.hashOf(passage.toByteArray())
        database.knowledgeV2Dao().insertRevision(KnowledgeV2RevisionEntity(revisionId, id, 1, hash, fullContent = passage))
        assertNull(
            publisher.validate(generation, revisionId, hash) { texts ->
                KnowledgeContentStore.hashOf(texts.joinToString("").toByteArray())
            },
        )
        publisher.publish(generation, revisionId)
        val citation = RagCitation(
            1, id, "Indexed source", "$generation#0", 0, "north stair", 1f, "knowledge_v2",
            revisionId = revisionId, locator = "p5s2", generationId = generation,
        )
        val verified = rag.resolveCitationSource(citation)
        assertEquals(passage, verified.sourceText)
        assertFalse(verified.canOpenDocument)
        val latest = KnowledgeDocEntity(id = id, title = "User document", fileType = "txt", content = passage, contentHash = hash)
        docs.upsert(latest)
        assertTrue(rag.resolveCitationSource(citation).canOpenDocument)
        docs.upsert(latest.copy(contentHash = "different-version"))
        assertFalse(rag.resolveCitationSource(citation).canOpenDocument)
        assertNull(rag.resolveCitationSource(citation.copy(locator = "p8s1")).sourceText)
        assertNull(rag.resolveCitationSource(citation.copy(generationId = "other")).sourceText)
        docs.upsert(KnowledgeDocEntity(id = id, title = "Attachment", fileType = io.zer0.muse.rag.SessionAttachment.FILE_TYPE))
        assertNull(rag.resolveCitationSource(citation).sourceText)
    }

    @Test
    fun keywordRepairRestoresTheFullTextIndexFromSavedChunks() = runBlocking {
        val doc = KnowledgeDocEntity(id = "keyword", title = "Keyword document", fileType = "txt")
        docs.upsert(doc)
        val generation = ProcessWriteGate.generation
        rag.saveDocumentBody(doc, "recoverableword content", config, generation)
        val saved = docs.getById(doc.id)
        val indexedChunks = chunks.getByDoc(doc.id).map { it.id to it.content }
        database.openHelper.writableDatabase.execSQL("DROP TABLE knowledge_chunks_fts")
        rag.repairKnowledgeKeywordIndex(generation)
        assertTrue(fts.searchBm25("recoverableword", 4).isNotEmpty())
        assertEquals(saved, docs.getById(doc.id))
        assertEquals(indexedChunks, chunks.getByDoc(doc.id).map { it.id to it.content })
    }

    @Test
    fun mixedEmbeddingVersionsStayVisibleAfterTheNewestDocumentIsReindexed() = runBlocking {
        val active = "embed:local_keyword"
        val stale = KnowledgeDocEntity(
            id = "stale",
            title = "Old index",
            fileType = "txt",
            chunkCount = 2,
            embeddingModel = "embed:cloud:old:model",
        )
        docs.upsert(stale)
        docs.upsert(stale.copy(id = "current", embeddingModel = active))
        assertTrue(docs.observeLibraryEmbeddingMismatch(active, active).first())
        docs.upsert(stale.copy(embeddingModel = active))
        docs.upsert(stale.copy(id = "internal", isInternal = true))
        assertFalse(docs.observeLibraryEmbeddingMismatch(active, active).first())
    }

    @Test
    fun failedReplacementRollsBackBodyChunksAndKeywordIndexThenRetryPublishesAllThree() = runBlocking {
        val generation = ProcessWriteGate.generation
        val doc = KnowledgeDocEntity(id = "body", title = "Body", fileType = "txt")
        docs.upsert(doc)
        rag.saveDocumentBody(doc, "legacyword content", config, generation)
        val original = requireNotNull(docs.getById(doc.id))
        val oldChunks = chunks.getByDoc(doc.id).map { it.content }
        assertTrue(fts.searchBm25("legacyword", 8).isNotEmpty())

        database.openHelper.writableDatabase.execSQL(
            """
            CREATE TRIGGER reject_replacement BEFORE INSERT ON knowledge_chunks
            WHEN NEW.content LIKE '%replacementword%'
            BEGIN SELECT RAISE(ABORT, 'injected replacement failure'); END
            """.trimIndent(),
        )
        val failure = runCatching { rag.saveDocumentBody(original, "replacementword content", config, generation) }.exceptionOrNull()
        assertTrue(failure?.message.orEmpty().contains("injected replacement failure"))
        assertEquals(original, docs.getById(doc.id))
        assertEquals(oldChunks, chunks.getByDoc(doc.id).map { it.content })
        assertTrue(fts.searchBm25("legacyword", 8).isNotEmpty())
        assertTrue(fts.searchBm25("replacementword", 8).isEmpty())

        database.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_replacement")
        docs.updateTitle(doc.id, "Renamed during editing", System.currentTimeMillis())
        rag.saveDocumentBody(original, "replacementword content", config, generation)
        val saved = requireNotNull(docs.getById(doc.id))
        assertEquals("Renamed during editing", saved.title)
        assertEquals("replacementword content", saved.content)
        assertEquals(saved.chunkCount, chunks.getByDoc(doc.id).size)
        assertTrue(fts.searchBm25("legacyword", 8).isEmpty())
        assertTrue(fts.searchBm25("replacementword", 8).isNotEmpty())
        val stale = runCatching { rag.saveDocumentBody(original, "stale update", config, generation) }.exceptionOrNull()
        assertTrue(stale is KnowledgeDocumentChanged)
        assertEquals(saved, docs.getById(doc.id))
    }

    @Test
    fun bulkReindexReadsPastThePreviewAndPreservesTheIndexIfTheSourceHasChanged() = runBlocking {
        val full = "x".repeat(65_535) + "🙂 " + "notes ".repeat(74_000) + " beyondpreviewtail"
        val source = File(directory, "original.txt").apply { writeText(full) }
        val doc = KnowledgeDocEntity(
            id = "long-text",
            title = "Long text",
            fileType = "txt",
            filePath = source.toUri().toString(),
            content = full.take(KNOWLEDGE_DOCUMENT_PREVIEW_CHARS),
            contentHash = RagService.computeContentHash(full),
        )
        docs.upsert(doc)
        assertTrue(rag.reindexAllInKbs(listOf(doc.kbId), config).isEmpty())
        val indexed = requireNotNull(docs.getById(doc.id))
        assertEquals(doc.contentHash, indexed.contentHash)
        assertFalse(indexed.content.contains("beyondpreviewtail"))
        assertTrue(chunks.getByDoc(doc.id).any { it.content.contains("beyondpreviewtail") })
        assertTrue(fts.searchBm25("beyondpreviewtail", 8).isNotEmpty())

        source.writeText("changed original")
        val failure = runCatching { rag.reindexDocument(doc.id, config) }.exceptionOrNull()
        assertTrue(failure is KnowledgeSourceChanged)
        assertEquals(indexed, docs.getById(doc.id))
        assertTrue(fts.searchBm25("beyondpreviewtail", 8).isNotEmpty())
        docs.upsert(KnowledgeDocEntity(id = "short-text", title = "Short note", fileType = "txt", content = "Current note"))
        val progress = mutableListOf<Pair<Int, Int>>()
        val result = rag.reindexKnowledgeLibraries(listOf(doc.kbId), config) { done, total -> progress += done to total }
        assertEquals(listOf(0 to 2, 1 to 2, 2 to 2), progress)
        assertEquals(1, result.succeeded)
        assertEquals(doc.title, result.failures.single().title)
        assertEquals(KnowledgeIndexIssue.SourceChanged, result.failures.single().issue)
    }

    @Test
    fun bulkReindexCanRebuildSavedPageLocationsWithoutTheOriginalFile() = runBlocking {
        val blocks = listOf(
            ParsedBlock(text = "first section", page = 1, section = 1, kind = "paragraph"),
            ParsedBlock(text = "review section", page = 3, section = 2, kind = "paragraph"),
        )
        val artifact = KnowledgeParsedArtifact.of("pdf", "original", ParseCoverage.COMPLETE, blocks)
        val doc = KnowledgeDocEntity(
            id = "pdf",
            title = "Imported PDF",
            fileType = "pdf",
            filePath = File(directory, "not-present.pdf").toUri().toString(),
            content = KnowledgeParsedArtifact.joinedText(blocks),
            contentHash = artifact.contentHash,
            metadataJson = KnowledgeParsedArtifact.attach("{}", artifact),
        )
        docs.upsert(doc)
        assertTrue(rag.reindexAllInKbs(listOf(doc.kbId), config).isEmpty())
        val locators = chunks.getByDoc(doc.id).map {
            AppJson.parseToJsonElement(it.metadataJson).jsonObject["locator"]?.jsonPrimitive?.content
        }
        assertEquals(listOf("p1s1", "p3s2"), locators)
    }
}
