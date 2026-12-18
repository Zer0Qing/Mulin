package io.zer0.muse.data

import androidx.annotation.StringRes
import io.zer0.muse.R
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

@Serializable
internal data class DailyBriefingRecord(
    val date: String,
    val text: String,
    val slotKey: String? = null,
    val assistantId: String? = null,
    val assistantName: String? = null,
    val source: BriefingSource? = null,
    val followUpId: String? = null,
    val read: Boolean = false,
    val kind: BriefingKind? = null,
    val image: BriefingImageRef? = null,
    val placement: BriefingPlacement = BriefingPlacement.FEED,
    val feedKey: String? = null,
    val observedAt: Long? = null,
    val article: BriefingArticle? = null,
    val topicId: String? = null,
    val contentFingerprint: String? = null,
    val spaceId: String? = null,
    val careThoughtId: String? = null,
    val careThoughtKind: String? = null,
) {
    val id: String get() = feedKey ?: slotKey ?: "legacy:$date"

    val isFollowUp: Boolean get() = followUpId != null
    val needsLiveText: Boolean get() = kind != null || article != null
    val isHomeSummaryProjection: Boolean get() = source == null && slotKey == null

    /** 自动归纳（来自会话）还是手写/旧版记录；手写条目不因自动整理而被覆盖或重复记账。 */
    fun origin(): DailyBriefingOrigin = if (source == null) DailyBriefingOrigin.MANUAL else DailyBriefingOrigin.ASSISTANT

    /** 归属日期保持落盘时的字符串，时区变化不回改历史。 */
    fun attributedDate(): LocalDate? = runCatching { LocalDate.parse(date) }.getOrNull()

    fun isInSpace(spaceId: String): Boolean = (source?.spaceId ?: this.spaceId)?.let { it == spaceId } ?: true

    fun hasSameOrigin(other: DailyBriefingRecord): Boolean {
        val origin = source ?: return false
        val otherOrigin = other.source ?: return false
        if (origin.spaceId != otherOrigin.spaceId || isFollowUp != other.isFollowUp) return false
        return if (isFollowUp) followUpId == other.followUpId
        else origin.sessionId == otherOrigin.sessionId && origin.messageId == otherOrigin.messageId &&
            origin.contentDigest == otherOrigin.contentDigest
    }

    fun time(): LocalTime? = slotKey?.substringAfter('#', "")?.let { raw ->
        runCatching { LocalTime.parse(raw, DateTimeFormatter.ofPattern("HHmm")) }.getOrNull()
    }

    fun continuationId(assistant: String): String = stableUuid("briefing:$id:$assistant")

    internal companion object {
        const val HOME_SUMMARY_FEED_PREFIX = "home-summary:"

        fun stableUuid(value: String): String = UUID.nameUUIDFromBytes(value.toByteArray(Charsets.UTF_8)).toString()

        fun fromHomeSummary(record: HomeSummaryRecord, zone: ZoneId = ZoneId.systemDefault()): DailyBriefingRecord {
            val localDate = Instant.ofEpochMilli(record.createdAt).atZone(zone).toLocalDate().toString()
            return DailyBriefingRecord(
                date = localDate,
                text = record.text,
                assistantId = record.assistantId.takeIf { it.isNotBlank() },
                assistantName = record.assistantName.takeIf { it.isNotBlank() },
                source = null,
                read = true,
                placement = BriefingPlacement.FEED,
                feedKey = "$HOME_SUMMARY_FEED_PREFIX${record.id}",
                observedAt = record.createdAt,
                spaceId = record.spaceId,
                careThoughtId = record.thoughtId,
                careThoughtKind = record.thoughtKind,
            )
        }
    }
}

@Serializable
internal enum class BriefingKind { CONTENT, BEFORE_EVENT, AFTER_EVENT }

/** 今日拾光条目来源：手写（含旧版每日总结）与助手整理。 */
internal enum class DailyBriefingOrigin { MANUAL, ASSISTANT }

@StringRes
internal fun dailyBriefingOriginLabelRes(origin: DailyBriefingOrigin): Int = when (origin) {
    DailyBriefingOrigin.MANUAL -> R.string.finish_i_h51_origin_manual
    DailyBriefingOrigin.ASSISTANT -> R.string.finish_i_h51_origin_assistant
}

/**
 * 跨日归档：按记录落盘的归属日期分组，不在展示时按当前时区重算，避免时区变化导致重复记账。
 */
internal fun List<DailyBriefingRecord>.archivedByAttributedDate(): List<Pair<LocalDate, List<DailyBriefingRecord>>> =
    mapNotNull { entry -> entry.attributedDate()?.let { it to entry } }
        .groupBy({ it.first }, { it.second })
        .toSortedMap(reverseOrder())
        .map { (date, entries) -> date to entries.sortedWith(briefingOrder) }

@Serializable
internal enum class BriefingPlacement { FEED, ARCHIVED, HIDDEN }

@Serializable
internal data class BriefingImageRef(val slot: Int, val digest: String)

internal enum class BriefingFilter {
    FEED, UNREAD, ARCHIVE, HIDDEN;

    fun includes(entry: DailyBriefingRecord, unreadOnOpen: Set<String>): Boolean = when (this) {
        FEED -> entry.placement == BriefingPlacement.FEED
        UNREAD -> entry.placement == BriefingPlacement.FEED && (!entry.read || entry.id in unreadOnOpen)
        ARCHIVE -> entry.placement == BriefingPlacement.ARCHIVED
        HIDDEN -> entry.placement == BriefingPlacement.HIDDEN
    }
}

internal fun List<DailyBriefingRecord>.briefingDayOrder(): List<DailyBriefingRecord> =
    sortedWith(compareBy<DailyBriefingRecord> { it.isFollowUp }
        .thenByDescending { it.source != null && it.image != null }
        .thenByDescending { it.source != null }
        .then(briefingOrder))

@Serializable
internal data class BriefingSource(
    val sessionId: String,
    val messageId: String,
    val spaceId: String,
    val contentDigest: String,
)

internal val briefingOrder = compareByDescending<DailyBriefingRecord> { it.date }
    .thenByDescending { it.slotKey }
    .thenByDescending { it.observedAt }
    .thenBy { it.id }

internal fun legacyBriefing(date: String?, text: String?): DailyBriefingRecord? {
    if (date.isNullOrBlank() || text.isNullOrBlank()) return null
    if (runCatching { LocalDate.parse(date) }.isFailure) return null
    return DailyBriefingRecord(date = date, text = text, read = true)
}
