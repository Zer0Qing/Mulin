package io.zer0.muse.tools

import io.zer0.muse.data.knowledge.KnowledgeDocEntity

internal object ProductHelpSearch {
    data class Passage(val title: String, val heading: String, val text: String, val score: Float)

    private val headings = Regex("(?m)^#{2,6}\\s+")
    private val words = Regex("[a-z0-9_]+|[\u3400-\u4dbf\u4e00-\u9fff]+")

    fun find(query: String, documents: List<KnowledgeDocEntity>, limit: Int, threshold: Float): List<Passage> {
        val queryTerms = terms(query)
        if (queryTerms.isEmpty()) return emptyList()
        val minimumMatches = minOf(queryTerms.size, 2)
        return documents.asSequence().flatMap { doc ->
            headings.split(doc.content).asSequence().mapIndexedNotNull { index, section ->
                val heading = if (index == 0) doc.title else section.substringBefore('\n').trim()
                val body = if (index == 0) section.trim() else section.substringAfter('\n', "").trim()
                if (body.isBlank()) return@mapIndexedNotNull null
                val bodyTerms = terms(body)
                val headingTerms = terms(heading)
                val matches = queryTerms.count { it in bodyTerms || it in headingTerms }
                if (matches < minimumMatches) return@mapIndexedNotNull null
                val headingMatches = queryTerms.count { it in headingTerms }
                val coverage = matches.toFloat() / queryTerms.size
                val score = 0.25f + 0.55f * coverage + 0.2f * headingMatches / queryTerms.size
                if (score < threshold) return@mapIndexedNotNull null
                val bestLine = body.lineSequence().filter(String::isNotBlank)
                    .maxByOrNull { line -> terms(line).count { it in queryTerms } }.orEmpty()
                val matchIndex = body.indexOf(bestLine).coerceAtLeast(0)
                val start = (matchIndex - CONTEXT_BEFORE_MATCH).coerceAtLeast(0)
                Passage(doc.title, heading, body.drop(start).take(PASSAGE_LIMIT), score)
            }
        }.sortedWith(compareByDescending<Passage> { it.score }.thenBy { it.title }.thenBy { it.heading })
            .take(limit).toList()
    }

    private fun terms(text: String): Set<String> = words.findAll(text.lowercase()).flatMap { match ->
        val word = match.value
        if (word.first().code < 128 || word.length == 1) {
            sequenceOf(word)
        } else {
            word.windowedSequence(2)
        }
    }.toSet()

    private const val CONTEXT_BEFORE_MATCH = 100
    private const val PASSAGE_LIMIT = 650
}
