package io.zer0.muse.knowledge.integration

import io.zer0.ai.core.KnowledgeCitationReplyProof
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.RagCitation
import io.zer0.ai.core.UIMessage
import io.zer0.common.Hashing
import kotlin.uuid.Uuid

private val knowledgeMarker = Regex("""\[K([1-9]\d{0,3})]""")
private val toolMarker = Regex("""\[K[1-9]\d{0,3}-[a-f0-9]{32}]""")

internal fun knowledgeCitationIndexes(answer: String): Set<Int> =
    knowledgeMarker.findAll(answer).map { it.groupValues[1].toInt() }.toSet()

/** A fresh ledger per reply attempt. Only the host can create a call or confirm its output. */
class KnowledgeTurnEvidence {
    private val nonce = Uuid.random().toString().replace("-", "")
    private val sourceIndexes = mutableMapOf<SourceKey, Int>()
    private val returned = mutableListOf<ReturnedPassage>()

    internal fun openCall(toolName: String, callId: String): Call? =
        if (toolName in knowledgeTools && callId.isNotBlank()) Call(this, callId) else null

    // 使用静态嵌套类并显式持有 owner，避免 Compose 编译器在增量编译时跳过 inner class 的 $stable 生成，
    // 导致持有该类型字段的外部数据类（如 ToolExecutionContext）在类初始化时抛 NoSuchFieldError。
    class Call internal constructor(
        private val owner: KnowledgeTurnEvidence,
        private val callId: String,
    ) {
        private val passages = mutableListOf<ReturnedPassage>()
        private var finished = false

        internal fun format(citation: RagCitation, excerpt: (String) -> String): String? = synchronized(owner) {
            if (finished || citation.snippet.isBlank() || citation.docId.isBlank() || citation.chunkId.isBlank()) {
                return@synchronized null
            }
            val key = SourceKey(citation.docId, citation.chunkId, citation.revisionId, citation.generationId, citation.locator)
            val index = owner.sourceIndexes[key] ?: (1000 + owner.sourceIndexes.size).takeIf { it <= 9999 }
                ?.also { owner.sourceIndexes[key] = it } ?: return@synchronized null
            val marker = "[K$index-${owner.nonce}]"
            val block = excerpt(marker)
            passages += ReturnedPassage(citation.copy(index = index, replyProof = null), callId, marker, block.trimEnd())
            block
        }

        internal fun finish(output: String, success: Boolean) = synchronized(owner) {
            if (finished) return@synchronized
            finished = true
            if (success) owner.returned += passages.filter { output.contains(it.block) }
            passages.clear()
        }
    }

    @Synchronized
    internal fun select(answer: String, requestToolResults: List<UIMessage>): Selection {
        val outputs = requestToolResults.filter { it.role == MessageRole.TOOL }.groupBy { it.toolCallId }
        val selected = returned.filter { passage ->
            passage.marker in answer && outputs[passage.callId].orEmpty().any { it.content.contains(passage.block) }
        }.distinctBy { it.citation.index }
        val normalized = selected.fold(answer) { text, passage ->
            text.replace(passage.marker, "[K${passage.citation.index}]")
        }
        return Selection(toolMarker.replace(normalized, ""), selected.map { SelectedCitation(it.citation, it.callId) })
    }

    internal data class Selection(val answer: String, val citations: List<SelectedCitation>)

    private data class SourceKey(
        val docId: String,
        val chunkId: String,
        val revision: String?,
        val generation: String?,
        val locator: String?,
    )

    private data class ReturnedPassage(val citation: RagCitation, val callId: String, val marker: String, val block: String)

    private companion object {
        val knowledgeTools = setOf("knowledge_search", "knowledge_read_doc")
    }
}

data class SelectedCitation internal constructor(val citation: RagCitation, val toolCallId: String)

internal fun bindKnowledgeCitations(
    citations: List<SelectedCitation>,
    sessionId: String,
    messageId: String,
    answer: String,
): List<RagCitation> {
    if (citations.isEmpty() || sessionId.isBlank() || messageId.isBlank()) return emptyList()
    val markers = knowledgeCitationIndexes(answer)
    val answerHash = Hashing.sha256Hex(answer)
    return citations.filter { it.citation.index in markers && it.toolCallId.isNotBlank() }.distinctBy { it.citation.index }.map {
        it.citation.copy(replyProof = KnowledgeCitationReplyProof(sessionId, messageId, answerHash, it.toolCallId))
    }
}

internal fun verifiedKnowledgeCitations(
    citations: List<RagCitation>,
    sessionId: String,
    messageId: String,
    answer: String,
): List<RagCitation> {
    if (citations.isEmpty()) return emptyList()
    val markers = knowledgeCitationIndexes(answer)
    val answerHash = Hashing.sha256Hex(answer)
    return citations.filter { citation ->
        val proof = citation.replyProof
        proof != null && proof.sessionId == sessionId && proof.messageId == messageId &&
            proof.answerHash == answerHash && proof.toolCallId.isNotBlank() && citation.index in markers
    }.distinctBy { it.index }
}

internal fun rebindFinishedReplyCitations(original: UIMessage, sessionId: String, renderedText: String): List<RagCitation> {
    val id = original.id.toString()
    val originalCitations = verifiedKnowledgeCitations(original.ragCitations, sessionId, id, original.content)
    val selected = originalCitations.mapNotNull { citation ->
        citation.replyProof?.let { SelectedCitation(citation, it.toolCallId) }
    }
    return bindKnowledgeCitations(selected, sessionId, id, renderedText)
}

internal fun legacyKnowledgeCitationCandidates(citations: List<RagCitation>, answer: String): List<RagCitation> {
    val markers = knowledgeCitationIndexes(answer)
    return citations.filter {
        it.replyProof == null && it.sourceType == RagCitation.SOURCE_KNOWLEDGE && !it.isInternal &&
            it.matchType == "tool_search" && it.index in markers && it.index >= 1000 &&
            it.revisionId?.startsWith("chunk-sha256:") == true && !it.locator.isNullOrBlank() && it.snippet.isNotBlank()
    }
}

internal fun matchesLegacyKnowledgeSearch(citation: RagCitation, output: String): Boolean {
    val marker = Regex.escape("[K${citation.index}]")
    val source = Regex.escape("(docId=${citation.docId}, chunkId=${citation.chunkId}")
    val keywordHeader = "^$marker [^\\r\\n]* $source\\)\\r?\\n"
    val vectorHeader = "^$marker 来源: [^\\r\\n]* $source, 相似度 [^\\r\\n]+\\)\\r?\\n    片段: "
    val header = Regex("(?:$keywordHeader|$vectorHeader)", RegexOption.MULTILINE)
    return header.findAll(output).any { output.startsWith(citation.snippet, it.range.last + 1) }
}
