package io.zer0.muse.knowledge.study

import io.zer0.muse.knowledge.retrieval.allowsAssistantLookup
import androidx.room.withTransaction
import io.zer0.ai.core.RagCitation
import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.data.knowledge.KnowledgeStudyTopicEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.rag.SessionAttachment
import io.zer0.muse.ui.knowledge.KnowledgeParsedArtifact
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID

internal enum class StudyTopicAvailability { NO_SOURCES, SOURCE_MISSING, SOURCE_NO_TEXT, NEEDS_GENERATION, SOURCES_CHANGED, READY }

internal data class StudyTopicDetail(
    val topic: KnowledgeStudyTopicEntity,
    val sourceIds: List<String>,
    val availability: StudyTopicAvailability,
    val material: StudyTopicMaterial?,
)

internal data class StudyGeneration(val topic: KnowledgeStudyTopicEntity, val input: StudyInput, val restoreGeneration: Long)

internal data class StudySourceContext(val citation: RagCitation, val excerpt: String)

internal class StudyTopicStore(private val database: MuseDb, private val now: () -> Long = System::currentTimeMillis) {
    private val topics = database.knowledgeStudyTopicDao()
    private val documents = database.knowledgeDocDao()
    private val chunks = database.knowledgeChunkDao()
    private val v2 = database.knowledgeV2Dao()
    private val jobs = database.knowledgeJobDao()
    private val sourceIdsSerializer = ListSerializer(String.serializer())

    fun observeTopics(kbId: String) = topics.observeByKnowledgeBase(kbId)

    fun observeSources(kbId: String) = documents.observeStudySources(kbId, SessionAttachment.FILE_TYPE).map { rows ->
        val enabled = rows.map { it.id }.chunked(800).flatMap { documents.getByIds(it) }
            .filter { it.allowsAssistantLookup() }.mapTo(mutableSetOf()) { it.id }
        rows.filter { it.id in enabled && !SessionAttachment.isSessionAttachmentDocId(it.id) }
    }

    fun observeTopic(id: String) = database.invalidationTracker.createFlow(
        "knowledge_study_topics",
        "knowledge_docs",
        "knowledge_bases",
        "knowledge_v2_active_generation",
        "knowledge_v2_generations",
        "knowledge_v2_gen_chunks",
        "knowledge_chunks",
        "knowledge_v2_docs",
        "knowledge_v2_revisions",
    ).map { detail(id) }

    private suspend fun detail(id: String): StudyTopicDetail? = database.withTransaction {
        val topic = topics.get(id) ?: return@withTransaction null
        val ids = sourceIds(topic)
        val input = capture(topic, ids)
        val material = readMaterial(topic)
        val status = when {
            input.availability != StudyTopicAvailability.READY -> input.availability
            material == null -> StudyTopicAvailability.NEEDS_GENERATION
            !material.isCurrent(input.input) -> StudyTopicAvailability.SOURCES_CHANGED
            else -> StudyTopicAvailability.READY
        }
        StudyTopicDetail(topic, ids, status, material.takeIf { status == StudyTopicAvailability.READY })
    }

    suspend fun create(kbId: String, title: String, sourceIds: List<String>, id: String = UUID.randomUUID().toString()): String = write {
        val sources = validateSelection(kbId, title, sourceIds)
        val saved = topics.get(id)
        if (saved != null) {
            check(saved.kbId == kbId && saved.title == title.trim() && saved.sourceIdsJson == sources)
            return@write id
        }
        topics.insert(KnowledgeStudyTopicEntity(id, kbId, title.trim(), sources, null, 0, now()))
        id
    }

    suspend fun edit(topic: KnowledgeStudyTopicEntity, title: String, sourceIds: List<String>): Boolean = write {
        val sources = validateSelection(topic.kbId, title, sourceIds)
        topics.updateDefinition(topic.id, topic.revision, title.trim(), sources, now()) == 1
    }

    suspend fun delete(topic: KnowledgeStudyTopicEntity): Boolean = write {
        topics.delete(topic.id, topic.revision) == 1
    }

    suspend fun prepare(id: String): StudyGeneration? {
        val generation = ProcessWriteGate.generation
        return database.withTransaction {
            if (!canWrite(generation)) return@withTransaction null
            val topic = topics.get(id) ?: return@withTransaction null
            val input = capture(topic, sourceIds(topic))
            if (input.availability != StudyTopicAvailability.READY) return@withTransaction null
            StudyGeneration(topic, input.input, generation)
        }
    }

    suspend fun publish(generation: StudyGeneration, response: String): Boolean {
        val material = StudyDraftParser.parse(response, generation.input, now())
        return database.withTransaction {
            val topic = topics.get(generation.topic.id) ?: return@withTransaction false
            if (topic.revision != generation.topic.revision || !canWrite(generation.restoreGeneration)) return@withTransaction false
            val latest = capture(topic, sourceIds(topic))
            if (latest.availability != StudyTopicAvailability.READY || !material.isCurrent(latest.input) ||
                !canWrite(generation.restoreGeneration)
            ) {
                return@withTransaction false
            }
            val previous = readMaterial(topic)?.takeIf { it.isCurrent(latest.input) }?.cards.orEmpty().associateBy { it.id }
            val cards = material.cards.map { card ->
                previous[card.id]?.let {
                    card.copy(dueAt = it.dueAt, intervalDays = it.intervalDays, lastReviewedAt = it.lastReviewedAt)
                } ?: card
            }
            saveMaterial(topic, material.copy(cards = cards))
        }
    }

    suspend fun review(topic: KnowledgeStudyTopicEntity, cardId: String, remembered: Boolean): Boolean = write {
        val latest = topics.get(topic.id) ?: return@write false
        if (latest.revision != topic.revision) return@write false
        val material = readMaterial(latest) ?: return@write false
        val input = capture(latest, sourceIds(latest))
        if (input.availability != StudyTopicAvailability.READY || !material.isCurrent(input.input)) {
            return@write false
        }
        val at = now()
        if (material.cards.none { it.id == cardId && it.dueAt <= at }) return@write false
        saveMaterial(latest, material.copy(cards = material.cards.map { if (it.id == cardId) it.review(remembered, at) else it }))
    }

    suspend fun resolveCitation(topicId: String, citation: RagCitation): StudySourceContext? = database.withTransaction {
        val topic = topics.get(topicId) ?: return@withTransaction null
        val material = readMaterial(topic) ?: return@withTransaction null
        val cited = material.brief.any { citation in it.citations } || material.cards.any { citation in it.citations }
        if (!cited) return@withTransaction null
        val captured = capture(topic, sourceIds(topic))
        if (captured.availability != StudyTopicAvailability.READY || !material.isCurrent(captured.input)) return@withTransaction null
        val source = captured.input.excerpts.firstOrNull { it.citation.index == citation.index } ?: return@withTransaction null
        StudySourceContext(source.citation.copy(snippet = citation.snippet), source.text)
    }

    private suspend fun validateSelection(kbId: String, title: String, ids: List<String>): String {
        require(title.trim().length in 1..100)
        require(ids.size in 1..MAX_SOURCES && ids.distinct().size == ids.size)
        require(database.knowledgeBaseDao().getById(kbId) != null || kbId == "default")
        require(documents.getByIds(ids).count { belongsTo(it, kbId) } == ids.size) { "Study topic sources changed" }
        return AppJson.encodeToString(sourceIdsSerializer, ids)
    }

    private suspend fun capture(topic: KnowledgeStudyTopicEntity, ids: List<String>): Capture {
        if (ids.isEmpty()) return Capture(StudyTopicAvailability.NO_SOURCES)
        if (topic.kbId != "default" && database.knowledgeBaseDao().getById(topic.kbId) == null) {
            return Capture(StudyTopicAvailability.SOURCE_MISSING)
        }
        check(ids.size <= MAX_SOURCES && ids.distinct().size == ids.size)
        val selected = documents.getByIds(ids).filter { belongsTo(it, topic.kbId) && it.allowsAssistantLookup() }.associateBy { it.id }
        if (selected.size != ids.size) return Capture(StudyTopicAvailability.SOURCE_MISSING)
        val versions = mutableListOf<StudySourceVersion>()
        val excerpts = mutableListOf<StudyExcerpt>()
        for (id in ids) {
            val document = selected.getValue(id)
            val text = readEvidence(document)
            if (text.fragments.isEmpty()) return Capture(StudyTopicAvailability.SOURCE_NO_TEXT)
            val stamp = buildString {
                append(document.kbId).append('\n').append(document.createdAt).append('\n')
                append(document.contentHash).append('\n').append(Hashing.sha256Hex(document.content)).append('\n')
                append(text.revision.orEmpty()).append('\n').append(text.documentFingerprint.orEmpty()).append('\n')
                text.fragments.forEach { fragment ->
                    append(fragment.locator).append('\n').append(Hashing.sha256Hex(fragment.text)).append('\n')
                }
            }
            versions += StudySourceVersion(id, Hashing.sha256Hex(stamp))
            text.fragments.forEach { fragment ->
                val citation = RagCitation(
                    index = excerpts.size + 1, docId = id, docTitle = document.title,
                    chunkId = fragment.chunkId, chunkIndex = fragment.position, snippet = "", score = 0f,
                    matchType = "study_topic", revisionId = text.revision, locator = fragment.locator,
                )
                excerpts += StudyExcerpt(citation, fragment.text)
            }
        }
        return Capture(StudyTopicAvailability.READY, StudyInput(topic.title, versions, excerpts))
    }

    private suspend fun readEvidence(doc: KnowledgeDocEntity): Evidence {
        val artifact = KnowledgeParsedArtifact.read(doc.metadataJson)?.takeIf { KnowledgeParsedArtifact.matchesDocument(it, doc) }
        if (artifact != null) {
            val fragments = sampleOffsets(artifact.blocks.size).map { index ->
                val block = artifact.blocks[index]
                Fragment(block.text, KnowledgeParsedArtifact.locator(block), "", index)
            }.bounded()
            if (fragments.isNotEmpty()) return Evidence(artifact.revisionId, fragments)
        }
        val mirror = v2.getDoc(doc.id)?.takeIf { it.ownerType == "UserLibrary" && it.ownerId == doc.kbId }
        val revision = mirror?.currentRevisionId?.takeIf(String::isNotBlank)?.let { v2.getRevision(it) }
        if (revision != null && revision.docId == doc.id && revision.contentHash == doc.contentHash &&
            revision.fullContent.isNotBlank() && Hashing.sha256Hex(revision.fullContent) == revision.contentHash
        ) {
            return Evidence(revision.revisionId, inlineFragments(revision.fullContent))
        }
        val legacyInline = doc.filePath.isBlank() && doc.contentHash.isBlank()
        if (doc.content.isNotBlank() && (legacyInline || Hashing.sha256Hex(doc.content) == doc.contentHash)) {
            return Evidence(mirror?.currentRevisionId?.takeIf(String::isNotBlank), inlineFragments(doc.content))
        }
        val activeId = jobs.getActiveGeneration(doc.id)
        if (activeId != null) {
            val active = jobs.getGeneration(activeId)
            if (active == null || active.docId != doc.id || active.state != "ACTIVE" ||
                revision == null || active.revisionId != revision.revisionId || revision.docId != doc.id ||
                revision.contentHash != doc.contentHash
            ) {
                return Evidence(null, emptyList())
            }
            val fragments = sampleOffsets(active.chunkCount).mapNotNull { index ->
                val chunk = jobs.getActiveCitationChunk(doc.id, revision.revisionId, activeId, index)
                    ?: return@mapNotNull null
                Fragment(chunk.text, chunk.locator.ifBlank { "chunk:${index + 1}" }, "$activeId#$index", index)
            }.bounded()
            return Evidence(revision.revisionId, fragments, activeId)
        }
        val count = chunks.studyChunkCount(doc.id)
        if (count <= 0 || count != doc.chunkCount) return Evidence(null, emptyList())
        val samples = sampleOffsets(count).mapNotNull { offset ->
            val chunk = chunks.studyChunk(doc.id, offset) ?: return@mapNotNull null
            val meta = runCatching {
                AppJson.decodeFromString(
                    JsonObject.serializer(),
                    chunk.metadata,
                )
            }.getOrDefault(JsonObject(emptyMap()))
            val location = (meta["locator"] as? JsonPrimitive)?.content?.takeIf(String::isNotBlank) ?: "chunk:${chunk.position + 1}"
            Fragment(chunk.excerpt, location, chunk.id, chunk.position)
        }.bounded()
        return Evidence(mirror?.currentRevisionId?.takeIf(String::isNotBlank), samples, "$count:${doc.updatedAt}")
    }

    private fun inlineFragments(text: String): List<Fragment> {
        val size = (text.length - 1) / MAX_EXCERPT_CHARS + 1
        return sampleOffsets(size).map { index ->
            val start = index * MAX_EXCERPT_CHARS
            Fragment(text.substring(start, minOf(start + MAX_EXCERPT_CHARS, text.length)), "text:${start + 1}", "", index)
        }.bounded()
    }

    private fun List<Fragment>.bounded(): List<Fragment> = map { it.copy(text = it.text.trim().take(MAX_EXCERPT_CHARS)) }
        .filter { it.text.isNotBlank() }.distinctBy { it.text }

    private fun sampleOffsets(size: Int): List<Int> = if (size == 0) emptyList() else listOf(0, size / 2, size - 1).distinct()

    private fun sourceIds(topic: KnowledgeStudyTopicEntity): List<String> = resultOf {
        AppJson.decodeFromString(sourceIdsSerializer, topic.sourceIdsJson).also { ids ->
            require(ids.size <= MAX_SOURCES && ids.distinct().size == ids.size)
        }
    }.onError { _, error -> Logger.w("StudyTopic", "Invalid source selection (${error?.javaClass?.simpleName})") }.getOrNull().orEmpty()

    private fun readMaterial(topic: KnowledgeStudyTopicEntity): StudyTopicMaterial? = topic.materialJson?.let {
        resultOf { AppJson.decodeFromString(StudyTopicMaterial.serializer(), it) }
            .onError { _, error -> Logger.w("StudyTopic", "Invalid saved study material (${error?.javaClass?.simpleName})") }
            .getOrNull()
    }

    private suspend fun saveMaterial(topic: KnowledgeStudyTopicEntity, material: StudyTopicMaterial): Boolean =
        topics.updateMaterial(topic.id, topic.revision, AppJson.encodeToString(StudyTopicMaterial.serializer(), material), now()) == 1

    private fun belongsTo(doc: KnowledgeDocEntity, kbId: String): Boolean =
        doc.kbId == kbId && !doc.isInternal && doc.fileType != SessionAttachment.FILE_TYPE &&
            !SessionAttachment.isSessionAttachmentDocId(doc.id)

    private suspend fun <T> write(operation: suspend () -> T): T {
        val generation = ProcessWriteGate.generation
        return database.withTransaction {
            check(canWrite(generation)) { "Knowledge data was restored" }
            val result = operation()
            check(canWrite(generation)) { "Knowledge data was restored" }
            result
        }
    }

    private fun canWrite(generation: Long): Boolean = !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation

    private data class Capture(val availability: StudyTopicAvailability, val input: StudyInput = StudyInput("", emptyList(), emptyList()))
    private data class Evidence(val revision: String?, val fragments: List<Fragment>, val documentFingerprint: String? = null)
    private data class Fragment(val text: String, val locator: String, val chunkId: String, val position: Int)

    companion object {
        const val MAX_SOURCES = 10
        private const val MAX_EXCERPT_CHARS = 1_200
    }
}
