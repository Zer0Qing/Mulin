package io.zer0.muse.ui.chat

import io.zer0.muse.chat.InternalPromptMarkers
import io.zer0.muse.data.session.SearchResult
import io.zer0.muse.util.TokenEstimator

/** Selects and budgets current-session history before any request-local reduction. */
internal object ConversationRecallFormatter {
    private const val MAX_ITEM_CHARS = 800
    private const val HEADER = InternalPromptMarkers.RECALL_HEADER

    data class Item(
        val source: SearchResult,
        val rendered: String,
        val hasFullText: Boolean,
    )

    data class Selection(val items: List<Item> = emptyList()) {
        fun render(): String {
            if (items.isEmpty()) return ""
            return buildString {
                append(HEADER)
                items.forEach { append(it.rendered) }
            }
        }
    }

    fun build(query: String, results: List<SearchResult>, maxTokens: Int): String = select(query, results, maxTokens).render()

    fun select(query: String, results: List<SearchResult>, maxTokens: Int): Selection {
        if (query.isBlank() || maxTokens <= 0) return Selection()
        val headerTokens = TokenEstimator.estimate(HEADER)
        if (headerTokens >= maxTokens) return Selection()
        val usable = results.asSequence()
            .filter { it.role == "USER" || it.role == "ASSISTANT" }
            .filter { it.content.isNotBlank() || it.contentSnippet.isNotBlank() }
            .distinctBy { it.messageId }

        val items = mutableListOf<Item>()
        var usedTokens = headerTokens
        for (result in usable) {
            val role = if (result.role == "USER") InternalPromptMarkers.ROLE_USER else InternalPromptMarkers.ROLE_ASSISTANT
            val content = result.content.ifBlank { result.contentSnippet }.take(MAX_ITEM_CHARS)
            if (content.isBlank()) continue
            val prefix = "\n[$role] "
            val fullItem = prefix + content
            val itemTokens = TokenEstimator.estimate(fullItem)
            if (usedTokens + itemTokens > maxTokens) {
                val fitted = fitToTokenBudget(prefix, content, maxTokens - usedTokens)
                if (fitted.isNotEmpty()) items += Item(result, fitted, hasFullText = false)
                break
            }
            items += Item(result, fullItem, hasFullText = content == result.content)
            usedTokens += itemTokens
        }
        return Selection(items)
    }

    private fun fitToTokenBudget(prefix: String, content: String, budget: Int): String {
        var end = content.length
        while (end > 0) {
            val candidate = prefix + content.take(end)
            if (TokenEstimator.estimate(candidate) <= budget) return candidate
            end = (end * 0.8f).toInt().coerceAtMost(end - 1)
        }
        return ""
    }
}
