package io.zer0.muse.ui.common.form

import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.YearMonth

class MuseCalendarMotionTest {
    private val december = YearMonth.of(2026, 12)
    private val january = december.plusMonths(1)

    @Test fun monthEntryFollowsChronologyAcrossYearsAndMirrorsInRtl() {
        assertEquals(1f, calendarMonthEntryOffset(december, january, 0f, LayoutDirection.Ltr), 0f)
        assertEquals(-1f, calendarMonthEntryOffset(january, december, 0f, LayoutDirection.Ltr), 0f)
        assertEquals(-1f, calendarMonthEntryOffset(december, january, 0f, LayoutDirection.Rtl), 0f)
        assertEquals(0f, calendarMonthEntryOffset(december, december, 0f, LayoutDirection.Ltr), 0f)
    }

    @Test fun interruptedTurnUsesRemainingTravelForBothDirections() {
        assertEquals(0.4f, calendarMonthEntryOffset(december, january, 0.4f, LayoutDirection.Ltr), 0f)
        assertEquals(-0.4f, calendarMonthEntryOffset(january, december, 0.4f, LayoutDirection.Ltr), 0f)
    }
}
