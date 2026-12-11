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
) {
    val id: String get() = slotKey ?: "legacy:$date"

    fun time(): LocalTime? = slotKey?.substringAfter('#', "")?.let { raw ->
        runCatching { LocalTime.parse(raw, DateTimeFormatter.ofPattern("HHmm")) }.getOrNull()
    }

    fun continuationId(assistant: String): String = stableUuid("briefing:$id:$assistant")

    internal companion object {
        fun stableUuid(value: String): String = UUID.nameUUIDFromBytes(value.toByteArray(Charsets.UTF_8)).toString()
    }
}

@Serializable
internal data class BriefingSource(
    val sessionId: String,
    val messageId: String,
    val spaceId: String,
    val contentDigest: String,
)

internal val briefingOrder = compareByDescending<DailyBriefingRecord> { it.date }
    .thenByDescending { it.slotKey }

internal fun legacyBriefing(date: String?, text: String?): DailyBriefingRecord? {
    if (date.isNullOrBlank() || text.isNullOrBlank()) return null
    if (runCatching { LocalDate.parse(date) }.isFailure) return null
    return DailyBriefingRecord(date = date, text = text, read = true)
}
