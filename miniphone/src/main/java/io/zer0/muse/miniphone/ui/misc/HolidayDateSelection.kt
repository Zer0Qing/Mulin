package io.zer0.muse.miniphone.ui.misc

import java.time.Clock
import java.time.LocalDate
import java.time.MonthDay

private const val RECURRING_LEAP_YEAR = 2000

internal fun holidayPickerStart(
    confirmed: LocalDate?,
    once: Boolean,
    clock: Clock = Clock.systemDefaultZone(),
): LocalDate {
    val localDate = confirmed ?: LocalDate.now(clock)
    return if (once) localDate else localDate.withYear(RECURRING_LEAP_YEAR)
}

internal fun holidayDateKey(day: LocalDate, once: Boolean): String =
    if (once) day.toString() else MonthDay.from(day).toString().removePrefix("--")
