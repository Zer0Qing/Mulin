package io.zer0.muse.ui.stats

internal data class SettingsDashboardTokenUsage(
    val reported: Long?,
    val estimatedReply: Long?,
) {
    companion object {
        fun fromRecords(recordedRequests: Int, inputTokens: Long, outputTokens: Long, savedReplyChars: Long): SettingsDashboardTokenUsage =
            SettingsDashboardTokenUsage(
                reported = if (recordedRequests > 0) inputTokens + outputTokens else null,
                estimatedReply = if (savedReplyChars > 0) savedReplyChars / 2 else null,
            )
    }
}
