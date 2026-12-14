package io.zer0.muse.knowledge.integration

import androidx.room.withTransaction
import io.zer0.ai.core.RagCitation
import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.muse.data.knowledge.KnowledgeChunkDao
import io.zer0.muse.data.knowledge.KnowledgeDocDao
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.rag.SessionAttachment
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

private const val LEGACY_PROOF_PREFIX = "chunk-sha256:"
private const val BODY_PROOF_PREFIX = "body-sha256:"
private const val MAX_CONTEXT_CHARS = 4_000
private val evidenceWhitespace = Regex("\\s+")

internal fun normalizedEvidence(text: String): String = text.replace(evidenceWhitespace, " ").trim()

internal fun KnowledgeChunkDao.CitationChunk.citationLocator(): String =
    runCatching { AppJson.parseToJsonElement(metadata).jsonObject["locator"] as? JsonPrimitive }
        .onFailure { Logger.w("KnowledgeCitation", "Could not read a chunk locator", it) }
        .getOrNull()?.contentOrNull?.takeIf { it.isNotBlank() }
        ?: "chunk:${position + 1}"

internal fun KnowledgeChunkDao.CitationChunk.citationProof(): String =
    LEGACY_PROOF_PREFIX + Hashing.sha256Hex("$id\n$docId\n$position\n${citationLocator()}\n$text")

internal fun documentBodyCitation(doc: KnowledgeDocEntity, body: String, start: Int, end: Int, score: Float, matchType: String) =
    RagCitation(
        index = 0, docId = doc.id, docTitle = doc.title, chunkId = "body:$start:$end", chunkIndex = 0,
        snippet = body.substring(start, minOf(end, start + 200)), score = score, matchType = matchType,
        revisionId = BODY_PROOF_PREFIX + Hashing.sha256Hex(body), locator = "chars:${start + 1}–$end",
    )

internal class KnowledgeCitationEvidence(
    private val documents: KnowledgeDocDao,
    private val chunks: KnowledgeChunkDao,
    private val database: MuseDb?,
) {
    suspend fun resolve(citation: RagCitation): EvidenceSourceResolution =
        if (database == null) read(citation) else database.withTransaction { read(citation) }

    private suspend fun read(citation: RagCitation): EvidenceSourceResolution {
        val document = documents.getById(citation.docId)
        val v2 = citation.chunkId.contains('#')
        val mirror = if (v2) database?.knowledgeV2Dao()?.getDoc(citation.docId) else null
        val exists = document != null || mirror != null
        val visible = !citation.isInternal && citation.sourceType == RagCitation.SOURCE_KNOWLEDGE &&
            !SessionAttachment.isSessionAttachmentDocId(citation.docId) &&
            (document == null || !document.isInternal && document.fileType != SessionAttachment.FILE_TYPE)
        val bodyProof = citation.revisionId?.takeIf { it.startsWith(BODY_PROOF_PREFIX) }
        val hasProof = if (v2) {
            !citation.revisionId.isNullOrBlank()
        } else {
            bodyProof != null || citation.revisionId?.startsWith(LEGACY_PROOF_PREFIX) == true
        }
        val context = if (visible && hasProof && !citation.locator.isNullOrBlank()) {
            when {
                v2 -> readV2(citation)
                bodyProof != null && document != null -> readBody(document, citation, bodyProof)
                else -> readLegacy(citation)
            }
        } else {
            null
        }
        val sameDocumentVersion = visible && document != null && (bodyProof == null || context != null) && (
            !v2 || (
                mirror != null && mirror.ownerId == document.kbId && document.contentHash.isNotBlank() &&
                    database?.knowledgeV2Dao()?.getRevision(mirror.currentRevisionId)?.let {
                        it.docId == document.id && it.contentHash == document.contentHash
                    } == true
                )
            )
        return EvidenceSourceResolver.resolve(
            docId = citation.docId,
            docTitle = document?.title?.takeIf { visible && it.isNotBlank() } ?: citation.docTitle,
            revisionId = citation.revisionId,
            locator = citation.locator,
            snapshotText = citation.snippet,
            docExists = exists,
            revisionExists = context != null,
            hasRevisionInfo = hasProof,
            sourceText = context?.let { if (document != null) resolvedPassage(document, citation, it) else it },
            documentAvailable = sameDocumentVersion,
        )
    }

    private suspend fun readBody(document: KnowledgeDocEntity, citation: RagCitation, proof: String): String? {
        val body = if (BODY_PROOF_PREFIX + Hashing.sha256Hex(document.content) == proof) {
            document.content
        } else {
            val revisions = database?.knowledgeV2Dao() ?: return null
            val currentRevision = revisions.getDoc(document.id)?.currentRevisionId ?: return null
            revisions.getRevision(currentRevision)?.fullContent?.takeIf { BODY_PROOF_PREFIX + Hashing.sha256Hex(it) == proof }
                ?: return null
        }
        val range = citation.chunkId.split(':')
        if (range.size != 3 || range.first() != "body") return null
        val start = range[1].toIntOrNull() ?: return null
        val end = range[2].toIntOrNull() ?: return null
        if (start !in 0 until end || end > body.length || citation.locator != "chars:${start + 1}–$end") return null
        return verifiedContext(body.substring(start, end), citation.snippet)
    }

    private fun resolvedPassage(document: io.zer0.muse.data.knowledge.KnowledgeDocEntity, citation: RagCitation, fallback: String): String {
        val artifact = io.zer0.muse.ui.knowledge.KnowledgeParsedArtifact.read(document.metadataJson)
            ?.takeIf { io.zer0.muse.ui.knowledge.KnowledgeParsedArtifact.matchesDocument(it, document) }
            ?: return fallback
        val matching = artifact.blocks.firstOrNull {
            io.zer0.muse.ui.knowledge.KnowledgeParsedArtifact.locator(it) == citation.locator
        } ?: return fallback
        return verifiedContext(matching.text, citation.snippet) ?: fallback
    }

    private suspend fun readV2(citation: RagCitation): String? {
        val revision = citation.revisionId ?: return null
        val generation = citation.chunkId.substringBeforeLast('#')
        val position = citation.chunkId.substringAfterLast('#').toIntOrNull() ?: return null
        if (citation.generationId != null && citation.generationId != generation) return null
        val chunk = database?.knowledgeJobDao()?.getActiveCitationChunk(citation.docId, revision, generation, position)
            ?: return null
        if (chunk.locator != citation.locator) return null
        return verifiedContext(chunk.text, citation.snippet)
    }

    private suspend fun readLegacy(citation: RagCitation): String? {
        val chunk = chunks.getCitationChunks(listOf(citation.chunkId)).singleOrNull() ?: return null
        if (chunk.docId != citation.docId || chunk.citationProof() != citation.revisionId ||
            chunk.citationLocator() != citation.locator
        ) {
            return null
        }
        return verifiedContext(chunk.text, citation.snippet)
    }
}

internal fun verifiedContext(source: String, quote: String): String? {
    val text = normalizedEvidence(source)
    val excerpt = normalizedEvidence(quote)
    if (excerpt.isEmpty() || excerpt.length > MAX_CONTEXT_CHARS) return null
    val match = text.indexOf(excerpt)
    if (match < 0) return null
    val start = (match - (MAX_CONTEXT_CHARS - excerpt.length) / 2).coerceAtLeast(0)
    val end = minOf(text.length, start + MAX_CONTEXT_CHARS)
    val safeStart = if (start > 0 && text[start].isLowSurrogate()) start - 1 else start
    val safeEnd = if (end < text.length && text[end - 1].isHighSurrogate()) end + 1 else end
    return text.substring(safeStart, safeEnd)
}
