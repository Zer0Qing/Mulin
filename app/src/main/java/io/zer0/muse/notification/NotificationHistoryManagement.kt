package io.zer0.muse.notification

import io.zer0.muse.data.notification.NotificationHistoryStore

internal data class NotificationHistoryFilter(
    val query: String,
    val packageName: String?,
    val unreadOnly: Boolean,
    val activeOnly: Boolean,
) {
    fun select(records: List<NotificationRecord>): List<NotificationRecord> {
        val needle = query.trim().lowercase()
        return records.filter { record ->
            (packageName == null || record.packageName == packageName) &&
                (!unreadOnly || !record.isRead) &&
                (!activeOnly || record.isActive) &&
                (
                    needle.isEmpty() || record.packageName.lowercase().contains(needle) ||
                        record.title.lowercase().contains(needle) || record.text.lowercase().contains(needle)
                    )
        }
    }
}

internal data class NotificationHistoryClearPlan(
    val filter: NotificationHistoryFilter,
    val generation: Long,
    val recentVersions: Set<String>,
    val historyOnlyKeys: Set<NotificationHistoryKey>,
    val totalCount: Int,
    val outsideFilterCount: Int,
) {
    companion object {
        fun capture(
            filter: NotificationHistoryFilter,
            generation: Long,
            records: List<NotificationRecord>,
            entries: List<NotificationHistoryStore.Entry>,
        ): NotificationHistoryClearPlan {
            val pageKeys = records.mapTo(mutableSetOf()) {
                notificationHistoryKey(it.packageName, it.sourceKey, it.timestamp)
            }
            val pageTimes = records.mapTo(mutableSetOf()) { it.packageName to it.timestamp }
            // Legacy journal rows can only be matched to the recent list by package and time.
            val historyOnlyKeys = entries.map { notificationHistoryKey(it.packageName, it.sourceKey, it.atMillis) }
                .filterTo(mutableSetOf()) { key ->
                    key !in pageKeys && (key.sourceKey.isNotBlank() || (key.packageName to key.legacyTime) !in pageTimes)
                }
            val total = records.size + historyOnlyKeys.size
            return NotificationHistoryClearPlan(
                filter = filter,
                generation = generation,
                recentVersions = records.mapTo(mutableSetOf()) { it.historyVersion },
                historyOnlyKeys = historyOnlyKeys,
                totalCount = total,
                outsideFilterCount = total - filter.select(records).size,
            )
        }
    }
}

internal data class NotificationHistoryKey(
    val packageName: String,
    val sourceKey: String,
    val legacyTime: Long?,
)

private fun notificationHistoryKey(packageName: String, sourceKey: String, atMillis: Long) =
    NotificationHistoryKey(packageName, sourceKey, atMillis.takeIf { sourceKey.isBlank() })

internal enum class NotificationHistoryChange {
    Applied,
    Changed,
    Failed,
}
