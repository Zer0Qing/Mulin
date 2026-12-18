package io.zer0.muse.data

import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.memory.fact.FactDbProvider
import io.zer0.memory.fact.FactStore
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.assistant.hasKnowledgeSelection
import io.zer0.muse.data.knowledge.KnowledgeChunkDao
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.knowledge.retrieval.KnowledgeReadAccess
import io.zer0.muse.knowledge.retrieval.resolveReadAccess
import io.zer0.muse.rag.KnowledgeKeywordFallback
import io.zer0.muse.rag.RagService
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import org.koin.core.context.GlobalContext
import java.time.Instant
import java.time.format.DateTimeParseException

@Serializable
internal sealed interface BriefingLocalEvidence {
    val digest: String

    @Serializable
    data class Knowledge(
        val docId: String,
        val chunkId: String,
        override val digest: String,
        val offset: Int = 0,
    ) : BriefingLocalEvidence

    @Serializable
    data class Memory(
        val factId: Long,
        val source: BriefingSource,
        override val digest: String,
        val expiresAt: Long? = null,
    ) : BriefingLocalEvidence
}

internal data class BriefingLocalEvidenceContent(
    val title: String,
    val excerpt: String,
    val docId: String? = null,
    val chunkIndex: Int? = null,
    val page: Int? = null,
)

internal class Ui107BriefingEvidence(
    private val settings: SettingsRepository,
    private val assistants: AssistantRepository,
    private val sourceExcerpt: suspend (BriefingSource, String, String) -> String?,
) {
    suspend fun find(material: BriefingConversations.Material): BriefingLocalEvidence? {
        for (query in material.searchTerms.take(2)) {
            val evidence = findKnowledge(material.assistantId, query) ?: findMemory(material, query)
            if (evidence != null) return evidence
        }
        return null
    }

    suspend fun resolve(
        evidence: BriefingLocalEvidence,
        anchor: BriefingSource,
        assistantId: String,
    ): BriefingLocalEvidenceContent? = when (evidence) {
        is BriefingLocalEvidence.Knowledge -> resolveKnowledge(evidence, assistantId)
        is BriefingLocalEvidence.Memory -> resolveMemory(evidence, anchor, assistantId)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun changes(ref: BriefingLocalEvidence, assistantId: String): Flow<Unit> =
        ProcessWriteGate.restoreChanges.flatMapLatest {
            if (ProcessWriteGate.restoring) return@flatMapLatest flowOf(Unit)
            when (ref) {
                is BriefingLocalEvidence.Knowledge -> {
                    val db = GlobalContext.getOrNull()?.getOrNull<MuseDb>() ?: return@flatMapLatest flowOf(Unit)
                    merge(
                        settings.ragConfigFlow.map { },
                        db.invalidationTracker.createFlow("knowledge_docs", "knowledge_chunks", "knowledge_folders", "knowledge_bases")
                            .map { },
                    )
                }
                is BriefingLocalEvidence.Memory -> {
                    val provider = GlobalContext.getOrNull()?.getOrNull<FactDbProvider>() ?: return@flatMapLatest flowOf(Unit)
                    provider.getFactDb(assistantId).invalidationTracker.createFlow("facts").map { }
                }
            }
        }

    private suspend fun findKnowledge(assistantId: String, query: String): BriefingLocalEvidence.Knowledge? {
        val access = knowledgeAccess(assistantId) ?: return null
        val ids = access.docIds?.takeIf { it.isNotEmpty() } ?: return null
        val db = GlobalContext.getOrNull()?.getOrNull<MuseDb>() ?: return null
        val docs = db.knowledgeDocDao()
        val chunks = db.knowledgeChunkDao()
        val found = KnowledgeKeywordFallback.search(
            query, topK = 3, scopeDocIds = ids.toList(), metadataFilter = null,
            daos = KnowledgeKeywordFallback.SearchDaos(docs, chunks, db.knowledgeChunkFtsDao()),
        )
        for (hit in found) {
            if (hit.chunkId.isBlank() || !hit.snippet.contains(query, ignoreCase = true)) continue
            val doc = docs.getById(hit.docId)?.takeIf(access::allows) ?: continue
            val chunk = chunks.getCitationChunks(listOf(hit.chunkId)).singleOrNull() ?: continue
            val match = chunk.text.indexOf(query, ignoreCase = true)
            if (chunk.docId != doc.id || match < 0 || chunk.text.isSensitiveBriefingText()) continue
            val offset = (match - 55).coerceAtLeast(0)
            if (chunk.text.drop(offset).take(180).toBriefingExcerpt() == null) continue
            return BriefingLocalEvidence.Knowledge(doc.id, chunk.id, knowledgeDigest(doc, chunk), offset)
        }
        return null
    }

    private suspend fun resolveKnowledge(ref: BriefingLocalEvidence.Knowledge, assistantId: String): BriefingLocalEvidenceContent? {
        val access = knowledgeAccess(assistantId) ?: return null
        val db = GlobalContext.getOrNull()?.getOrNull<MuseDb>() ?: return null
        val doc = db.knowledgeDocDao().getById(ref.docId)?.takeIf(access::allows) ?: return null
        val chunk = db.knowledgeChunkDao().getCitationChunks(listOf(ref.chunkId)).singleOrNull() ?: return null
        if (chunk.docId != doc.id || knowledgeDigest(doc, chunk) != ref.digest) return null
        if (ref.offset !in chunk.text.indices || chunk.text.isSensitiveBriefingText()) return null
        val excerpt = chunk.text.drop(ref.offset).take(180).toBriefingExcerpt() ?: return null
        val metadata = try {
            AppJson.parseToJsonElement(chunk.metadata) as? JsonObject
        } catch (failure: SerializationException) {
            Logger.w("DailyBriefing", "Could not read the optional evidence page (${failure.javaClass.simpleName})")
            null
        }
        val page = (metadata?.get("page") as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 }
        return BriefingLocalEvidenceContent(doc.title, excerpt, doc.id, chunk.position, page)
    }

    private suspend fun knowledgeAccess(assistantId: String): KnowledgeReadAccess? {
        val assistant = assistants.getById(assistantId)?.takeIf { it.enabled && it.hasKnowledgeSelection } ?: return null
        if (!assistants.mergeRagConfigOverride(assistant, settings.getRagConfig()).enabled) return null
        val rag = GlobalContext.getOrNull()?.getOrNull<RagService>() ?: return null
        return rag.resolveReadAccess(assistant, assistants).takeIf { it.docIds?.isNotEmpty() == true }
    }

    private suspend fun findMemory(material: BriefingConversations.Material, query: String): BriefingLocalEvidence.Memory? {
        val source = material.source
        val store = factStore(material.assistantId) ?: return null
        val facts = store.searchFullTextScoped(query, "main", source.spaceId, limit = 4)
        for (fact in facts) {
            val ref = memoryRef(fact, source) ?: continue
            if (ref.source.messageId == source.messageId || resolveMemory(ref, source, material.assistantId) == null) continue
            return ref
        }
        return null
    }

    private suspend fun resolveMemory(
        ref: BriefingLocalEvidence.Memory,
        anchor: BriefingSource,
        assistantId: String,
    ): BriefingLocalEvidenceContent? {
        if (ref.source.spaceId != anchor.spaceId || ref.source.sessionId != anchor.sessionId) return null
        val store = factStore(assistantId) ?: return null
        val fact = store.getById(ref.factId) ?: return null
        if (memoryRef(fact, anchor) != ref || store.currentSearchMatches(listOf(fact), "main", anchor.spaceId).isEmpty()) return null
        val live = sourceExcerpt(ref.source, assistantId, anchor.spaceId) ?: return null
        val quote = fact.evidenceQuote?.trim()?.takeIf { it.isNotEmpty() && live.contains(it) } ?: return null
        return BriefingLocalEvidenceContent(title = "", excerpt = quote)
    }

    private suspend fun memoryRef(fact: FactStore.Fact, anchor: BriefingSource): BriefingLocalEvidence.Memory? {
        if (fact.scope != "main" || fact.spaceId != anchor.spaceId || fact.sessionId != anchor.sessionId ||
            fact.suppressedAt != null || fact.mergedIntoId != null || fact.conflictStatus == "pending"
        ) return null
        val messageId = fact.evidenceMessageId ?: return null
        val quote = fact.evidenceQuote?.trim()?.takeIf { it.toBriefingExcerpt() == it } ?: return null
        val expires = try {
            fact.expiresAt?.let(Instant::parse)?.toEpochMilli()
        } catch (failure: DateTimeParseException) {
            Logger.w("DailyBriefing", "Could not validate the memory expiration date", failure)
            return null
        }
        if (expires != null && expires <= System.currentTimeMillis()) return null
        val db = GlobalContext.getOrNull()?.getOrNull<MuseDb>() ?: return null
        val message = db.messageDao().getById(anchor.sessionId, messageId) ?: return null
        if (!message.content.contains(quote)) return null
        val origin = anchor.copy(messageId = messageId, contentDigest = briefingDigest(message.content))
        val digest = briefingDigest(listOf(fact.fact, quote, origin.contentDigest, expires).joinToString("\u0000"))
        return BriefingLocalEvidence.Memory(fact.id, origin, digest, expires)
    }

    private fun factStore(assistantId: String): FactStore? =
        GlobalContext.getOrNull()?.getOrNull<FactDbProvider>()?.getFactStore(assistantId)

    private fun knowledgeDigest(doc: KnowledgeDocEntity, chunk: KnowledgeChunkDao.CitationChunk): String =
        briefingDigest(listOf(doc.updatedAt, doc.contentHash, chunk.text, chunk.position, chunk.metadata).joinToString("\u0000"))
}
