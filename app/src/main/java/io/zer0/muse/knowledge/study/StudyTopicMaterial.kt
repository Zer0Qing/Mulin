package io.zer0.muse.knowledge.study

import io.zer0.ai.core.RagCitation
import io.zer0.common.AppJson
import io.zer0.common.Hashing
import kotlinx.serialization.Serializable

@Serializable
internal data class StudySourceVersion(val docId: String, val fingerprint: String)

internal data class StudyExcerpt(val citation: RagCitation, val text: String)

internal data class StudyInput(val topicTitle: String, val sources: List<StudySourceVersion>, val excerpts: List<StudyExcerpt>)

@Serializable
internal data class StudyBriefPoint(val text: String, val citations: List<RagCitation>)

@Serializable
internal data class StudyReviewCard(
    val id: String,
    val question: String,
    val answer: String,
    val citations: List<RagCitation>,
    val dueAt: Long,
    val intervalDays: Int = 0,
    val options: List<String> = emptyList(),
    val correctIndex: Int? = null,
    val lastReviewedAt: Long? = null,
) {
    val hasBeenReviewed: Boolean get() = lastReviewedAt != null || intervalDays > 0

    fun review(remembered: Boolean, now: Long): StudyReviewCard {
        val days = if (remembered) (intervalDays * 2).coerceIn(1, 90) else 0
        val delay = if (remembered) days * 86_400_000L else 600_000L
        return copy(dueAt = now + delay, intervalDays = days, lastReviewedAt = now)
    }
}

@Serializable
internal data class StudyTopicMaterial(
    val topicTitle: String,
    val sources: List<StudySourceVersion>,
    val brief: List<StudyBriefPoint>,
    val cards: List<StudyReviewCard>,
) {
    fun isCurrent(input: StudyInput): Boolean {
        if (topicTitle != input.topicTitle || sources != input.sources || brief.isEmpty() || cards.isEmpty()) return false
        val excerpts = input.excerpts.associateBy { it.citation.index }
        return (brief.map { it.citations } + cards.map { it.citations }).all { citations ->
            citations.isNotEmpty() && citations.all match@{ citation ->
                val excerpt = excerpts[citation.index] ?: return@match false
                citation.docId == excerpt.citation.docId && citation.chunkId == excerpt.citation.chunkId &&
                    citation.locator == excerpt.citation.locator && citation.revisionId == excerpt.citation.revisionId &&
                    quoteMatches(citation.snippet, excerpt.text)
            }
        }
    }
}

private val EXCERPT_WHITESPACE = Regex("\\s+")

private fun quoteMatches(quote: String, excerpt: String): Boolean =
    quote.length in 4..260 && excerpt.replace(EXCERPT_WHITESPACE, " ").contains(quote)

internal object StudyDraftParser {
    @Serializable
    private data class SourceClaim(val source: Int, val quote: String)

    @Serializable
    private data class Point(val text: String, val citations: List<SourceClaim>)

    @Serializable
    private data class Card(
        val question: String,
        val answer: String,
        val citations: List<SourceClaim>,
        val options: List<String> = emptyList(),
        val correctIndex: Int? = null,
    )

    @Serializable
    private data class Draft(val brief: List<Point>, val cards: List<Card>)

    fun parse(response: String, input: StudyInput, now: Long): StudyTopicMaterial {
        require(response.length <= 48_000) { "Study draft exceeds the expected response size" }
        val body = response.trim().let { text ->
            if (text.startsWith("```") && text.endsWith("```")) text.substringAfter('\n').dropLast(3).trim() else text
        }
        val draft = AppJson.decodeFromString(Draft.serializer(), body)
        require(draft.brief.size in 1..12 && draft.cards.size in 1..24) { "Study draft has no usable brief or cards" }
        val excerpts = input.excerpts.associateBy { it.citation.index }
        val brief = draft.brief.map { point ->
            StudyBriefPoint(point.text.checkedText(900), verifyCitations(point.citations, excerpts))
        }
        val cards = draft.cards.map { card ->
            val question = card.question.checkedText(320)
            val answer = card.answer.checkedText(900)
            val citations = verifyCitations(card.citations, excerpts)
            val evidence = citations.map { citation ->
                val version = input.sources.first { it.docId == citation.docId }
                "${version.fingerprint}\n${citation.snippet}"
            }.sorted().joinToString("\n\n")
            val options = card.options.map { it.checkedText(280) }
            require(
                options.isEmpty() && card.correctIndex == null ||
                    options.size in 2..4 && options.distinct().size == options.size &&
                    card.correctIndex != null && card.correctIndex in options.indices,
            ) { "Invalid study answer options" }
            val expectedAnswer = card.correctIndex?.let(options::get)
            val identity = if (expectedAnswer == null) answer else "$expectedAnswer\n$answer"
            val id = Hashing.sha256Hex("$question\n\n$identity\n\n$evidence")
            StudyReviewCard(id, question, answer, citations, now, options = options, correctIndex = card.correctIndex)
        }.distinctBy { it.id }
        return StudyTopicMaterial(input.topicTitle, input.sources, brief, cards)
    }

    private fun verifyCitations(claims: List<SourceClaim>, excerpts: Map<Int, StudyExcerpt>): List<RagCitation> {
        require(claims.size in 1..4) { "Every point and card needs a source excerpt" }
        return claims.map { claim ->
            val excerpt = requireNotNull(excerpts[claim.source]) { "Study draft cites an unknown excerpt" }
            val quote = claim.quote.checkedText(260).replace(EXCERPT_WHITESPACE, " ")
            require(quoteMatches(quote, excerpt.text)) { "Study draft quote differs from the source" }
            excerpt.citation.copy(snippet = quote)
        }.distinct()
    }

    private fun String.checkedText(maximum: Int): String = trim().also {
        require(it.isNotBlank() && it.length <= maximum) { "Invalid study draft text length" }
    }
}
