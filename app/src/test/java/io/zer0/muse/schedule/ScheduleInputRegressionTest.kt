package io.zer0.muse.schedule

import io.zer0.muse.data.ProactiveMessageConfig
import io.zer0.muse.data.schedule.ScheduledTaskEntity
import io.zer0.muse.proactive.permitsPublication
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone

class ScheduleInputRegressionTest {
    @Test
    fun runningServiceReactsToDisableReenableRenewalAndDestruction() = runTest {
        val enabled = MutableStateFlow(false)
        val events = mutableListOf<String>()
        val job = launch { observeWakeLock(enabled, { events += "held" }, { events += "released" }) }
        runCurrent()
        assertTrue(events.isEmpty())
        enabled.value = true
        runCurrent()
        advanceTimeBy(23 * 3_600_000L)
        runCurrent()
        assertEquals(listOf("held", "held"), events)
        enabled.value = false
        runCurrent()
        assertEquals("released", events.last())
        enabled.value = true
        runCurrent()
        job.cancelAndJoin()
        assertEquals(listOf("held", "held", "released", "held", "released"), events)
    }

    @Test
    fun cycleDraftsAndFirstRunAreModeSpecific() {
        val monday = "30 8 * * 1"
        assertEquals("1", ScheduleInput.weeklyDay(monday, 3))
        assertEquals("1,3", ScheduleInput.weeklyDay("0 8 * * 1,3", 5))
        assertEquals("3", ScheduleInput.weeklyDay("", 3))
        assertEquals(monday, ScheduleInput.toolExpression("weekly", null, "weekly", monday))
        assertEquals("", ScheduleInput.toolExpression("hourly", monday, "weekly", monday))
        assertEquals("", ScheduleInput.toolExpression("cron", null, "weekly", monday))
        assertEquals(0L, ScheduledTaskRunner.initialNextRunAt("cron", "1 9", 100L))
        assertEquals(0L, ScheduledTaskRunner.initialNextRunAt("invalid", "", 100L))
        assertEquals(60_100L, ScheduledTaskRunner.initialNextRunAt("once", "", 100L))
        assertEquals(listOf(3_600_100L, 7_200_100L, 10_800_100L), ScheduledTaskRunner.previewUpcomingRuns("hourly", "", 0, 100))
    }

    @Test
    fun hoursCannotWrapClampOrConsumeOnlyAPrefix() {
        for (bad in listOf("", " ", "24", "99", "230", "-1", "2x")) assertNull(ScheduleInput.hour(bad))
        assertEquals(0, ScheduleInput.hour("00"))
        assertEquals(23, ScheduleInput.hour("23"))
        assertTrue(ScheduledTaskRunner.matchesScheduledHours(0, 23, 1))
        assertFalse(ScheduledTaskRunner.matchesScheduledHours(2, 23, 1))
        val now = LocalDate.of(2026, 4, 1).atTime(23, 30).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val config = ProactiveMessageConfig(enabled = true, allowedHourStart = 8, allowedHourEnd = 22)
        assertFalse(config.permitsPublication(now))
        assertTrue(config.copy(allDayAllowed = true).permitsPublication(now))
        assertFalse(config.copy(enabled = false, allDayAllowed = true).permitsPublication(now))
    }

    @Test
    fun timeZoneChangeRebasesOnlyFutureWallClockSlots() {
        val original = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
            val now = Instant.parse("2026-03-07T10:00:00Z").toEpochMilli()
            val row = ScheduledTaskEntity("clock", "clock", interval = "daily", cronExpr = "0 9 * * *", nextRunAt = now + 1_000)
            val next = requireNotNull(ScheduleClockWorker.nextWallClockRun(row, now))
            assertEquals(Instant.parse("2026-03-07T14:00:00Z").toEpochMilli(), next)
            assertEquals(
                Instant.parse("2026-03-08T13:00:00Z").toEpochMilli(),
                ScheduledTaskRunner.computeNextRun("daily", row.cronExpr, next),
            )
            for (fixed in listOf(
                row.copy(interval = "once"),
                row.copy(cronExpr = ""),
                row.copy(retryCount = 1),
                row.copy(nextRunAt = Long.MAX_VALUE),
                row.copy(nextRunAt = now),
                row.copy(enabled = false),
            )) {
                assertNull(ScheduleClockWorker.nextWallClockRun(fixed, now))
            }
        } finally {
            TimeZone.setDefault(original)
        }
    }
}
