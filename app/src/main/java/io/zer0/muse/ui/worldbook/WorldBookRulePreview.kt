package io.zer0.muse.ui.worldbook

import io.zer0.common.Logger
import io.zer0.muse.worldbook.WorldBookEntryEntity
import io.zer0.muse.worldbook.WorldBookEntryIssue
import io.zer0.muse.worldbook.WorldBookRepository
import io.zer0.muse.worldbook.activationIssue

internal data class WorldBookPreviewInput(
    val question: String = "",
    val assistantId: String? = null,
    val submitted: Boolean = false,
    val baseline: Map<String, WorldBookPreviewStatus>? = null,
) {
    fun editQuestion(value: String) = copy(question = value, submitted = false, baseline = null)

    fun selectAssistant(id: String?) = if (id == assistantId) this else copy(assistantId = id, baseline = null)

    fun previousRulesOutsideScope(currentStatuses: Map<String, WorldBookPreviewStatus>) =
        baseline?.keys?.any { it !in currentStatuses } == true
}

internal data class WorldBookPreviewRow(
    val id: String,
    val name: String,
    val assistantSpecific: Boolean,
    val status: WorldBookPreviewStatus,
)

internal enum class WorldBookPreviewStatus {
    MATCHED,
    ALWAYS_ACTIVE,
    DISABLED,
    NO_CONTENT,
    NO_KEYWORDS,
    NO_MATCH,
    NEEDS_HISTORY,
    INVALID_REGEX;

    val isMatch: Boolean get() = this == MATCHED || this == ALWAYS_ACTIVE
}

internal class WorldBookRulePreview(private val repository: WorldBookRepository) {
    fun evaluate(entries: List<WorldBookEntryEntity>, assistantId: String?, question: String): List<WorldBookPreviewRow> {
        if (question.isBlank()) return emptyList()
        return Logger.withoutLogging {
            entries.mapNotNull { entry ->
                // Filter before evaluation so the result carries no details of out-of-scope rules.
                if (entry.assistantId != null && entry.assistantId != assistantId) return@mapNotNull null
                WorldBookPreviewRow(entry.id, entry.name, entry.assistantId != null, status(entry, question))
            }
        }
    }

    private fun status(entry: WorldBookEntryEntity, question: String): WorldBookPreviewStatus {
        if (!entry.enabled) return WorldBookPreviewStatus.DISABLED
        return when (entry.activationIssue()) {
            WorldBookEntryIssue.MISSING_CONTENT -> WorldBookPreviewStatus.NO_CONTENT
            WorldBookEntryIssue.MISSING_KEYWORDS -> WorldBookPreviewStatus.NO_KEYWORDS
            WorldBookEntryIssue.INVALID_REGEX -> WorldBookPreviewStatus.INVALID_REGEX
            null -> when {
                entry.alwaysActive -> WorldBookPreviewStatus.ALWAYS_ACTIVE
                repository.matchAgainst(listOf(entry), question).isNotEmpty() -> WorldBookPreviewStatus.MATCHED
                entry.scanDepth > 1 -> WorldBookPreviewStatus.NEEDS_HISTORY
                else -> WorldBookPreviewStatus.NO_MATCH
            }
        }
    }
}
