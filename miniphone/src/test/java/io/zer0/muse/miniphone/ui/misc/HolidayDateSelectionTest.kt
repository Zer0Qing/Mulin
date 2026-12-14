package io.zer0.muse.miniphone.ui.misc

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class HolidayDateSelectionTest {
    @Test
    fun `picker starts on the local calendar day across the UTC date boundary`() {
        val instant = Instant.parse("2028-02-29T10:30:00Z")
        val west = Clock.fixed(instant, ZoneId.of("Pacific/Honolulu"))
        val east = Clock.fixed(instant, ZoneId.of("Pacific/Kiritimati"))

        assertEquals(LocalDate.of(2028, 2, 29), holidayPickerStart(null, once = true, clock = west))
        assertEquals(LocalDate.of(2028, 3, 1), holidayPickerStart(null, once = true, clock = east))
        assertEquals("02-29", holidayDateKey(holidayPickerStart(null, once = false, clock = west), once = false))
        assertEquals("03-01", holidayDateKey(holidayPickerStart(null, once = false, clock = east), once = false))
    }

    @Test
    fun `reopening confirmed dates preserves day and emits existing keys`() {
        val clock = Clock.fixed(Instant.parse("2027-01-01T00:00:00Z"), ZoneId.of("UTC"))
        val leapDay = LocalDate.of(2028, 2, 29)

        val yearly = holidayPickerStart(leapDay, once = false, clock = clock)
        val once = holidayPickerStart(leapDay, once = true, clock = clock)
        assertEquals(LocalDate.of(2000, 2, 29), yearly)
        assertEquals("02-29", holidayDateKey(yearly, once = false))
        assertEquals("2028-02-29", holidayDateKey(once, once = true))
        assertEquals("0001-01-01", holidayDateKey(LocalDate.of(1, 1, 1), once = true))
        assertEquals("9999-12-31", holidayDateKey(LocalDate.of(9999, 12, 31), once = true))
    }
}
