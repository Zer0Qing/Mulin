package io.zer0.muse.ui.common

import io.zer0.muse.data.DailyBriefingRecord

private const val FEED_DATE_PREFIX = "date:"

internal fun briefingFeedDateKey(date: String): String = FEED_DATE_PREFIX + date

internal class BriefingModeEntries(
    val feed: List<DailyBriefingRecord>,
    val paper: List<DailyBriefingRecord>,
) {
    fun paperForFeedKey(key: String?): String? {
        if (key == null) return null
        paper.firstOrNull { it.id == key }?.let { return it.id }
        val date = if (key.startsWith(FEED_DATE_PREFIX)) {
            key.removePrefix(FEED_DATE_PREFIX)
        } else {
            feed.firstOrNull { it.id == key }?.date ?: return null
        }
        return (paper.firstOrNull { it.date <= date } ?: paper.lastOrNull())?.id
    }

    fun feedIndexForPaper(id: String): Int? {
        val edition = paper.firstOrNull { it.id == id } ?: return null
        var index = 0
        var date: String? = null
        for (entry in feed) {
            val startsDay = entry.date != date
            // For the first story of the day, leave its date heading visible.
            if (entry.id == edition.id) return index
            if (startsDay) {
                date = entry.date
                index++
            }
            index++
        }
        return null
    }
}
