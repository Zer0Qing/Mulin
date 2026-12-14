package io.zer0.muse.ui.translate

import java.util.UUID

data class TranslateHistoryDeletionRow(val id: String, val createdAt: Long, val favorite: Boolean)

sealed interface TranslateHistoryDeletionResult {
    data object Deleted : TranslateHistoryDeletionResult
    data class Changed(val rows: List<TranslateHistoryDeletionRow>) : TranslateHistoryDeletionResult
}

internal enum class TranslateHistoryDeletionScope(val includesFavorites: Boolean) {
    Unstarred(false),
    All(true),
}

internal sealed interface TranslateHistoryDeletion {
    data object Idle : TranslateHistoryDeletion
    data object Loading : TranslateHistoryDeletion

    data class Preview(
        val scope: TranslateHistoryDeletionScope,
        val rows: List<TranslateHistoryDeletionRow>,
        val refreshed: Boolean = false,
        val requestId: UUID = UUID.randomUUID(),
    ) : TranslateHistoryDeletion {
        val totalCount = rows.size
        val favoriteCount = rows.count { it.favorite }
        val deletionCount = if (scope.includesFavorites) totalCount else totalCount - favoriteCount
    }

    data class Submitting(val preview: Preview) : TranslateHistoryDeletion
}
