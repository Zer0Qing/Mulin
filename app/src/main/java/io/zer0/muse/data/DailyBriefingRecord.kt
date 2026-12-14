package io.zer0.muse.data

import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.LocalTime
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
) {
    val id: String get() = feedKey ?: slotKey ?: "legacy:$date"

    val isFollowUp: Boolean get() = followUpId != null
    val needsLiveText: Boolean get() = kind != null || article != null

    fun isInSpace(spaceId: String): Boolean = source?.spaceId?.let { it == spaceId } ?: true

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
        fun stableUuid(value: String): String = UUID.nameUUIDFromBytes(value.toByteArray(Charsets.UTF_8)).toString()
    }
}

@Serializable
internal enum class BriefingKind { CONTENT, BEFORE_EVENT, AFTER_EVENT }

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
