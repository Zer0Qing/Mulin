package io.zer0.muse.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal data class AcquaintanceOwner(val kind: Kind, val id: String) {
    enum class Kind(val wireName: String) { ASSISTANT("assistant"), GROUP("group") }

    val preferenceName: String get() = "acquaintance_date_${kind.wireName}_$id"
}

internal fun validAcquaintanceDate(epochDay: Long, today: LocalDate): LocalDate? =
    epochDay.takeIf { it in LocalDate.MIN.toEpochDay()..today.toEpochDay() }?.let(LocalDate::ofEpochDay)

internal fun resolveAcquaintanceDate(overrideEpochDay: Long?, createdAtMillis: Long?, today: LocalDate, zone: ZoneId): LocalDate? {
    val selectedDate = overrideEpochDay?.let { validAcquaintanceDate(it, today) }
    if (selectedDate != null) return selectedDate
    return createdAtMillis?.takeIf { it > 0L }
        ?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
        ?.takeIf { it <= today }
}

internal fun acquaintanceDays(start: LocalDate, today: LocalDate): Int =
    (today.toEpochDay() - start.toEpochDay()).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
