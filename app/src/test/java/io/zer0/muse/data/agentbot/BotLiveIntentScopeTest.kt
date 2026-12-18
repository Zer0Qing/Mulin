package io.zer0.muse.data.agentbot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class BotLiveIntentScopeTest {
    private val task = BotTaskEntity(taskId = "task-1", status = BotTaskStatus.WAITING_APPROVAL)
    private val receipt = Clock.fixed(Instant.parse("2026-12-31T16:30:00Z"), ZoneOffset.UTC)
    private val zone = ZoneId.of("Asia/Singapore")

    @Test
    fun monthAndWeekUseTheUserZoneAndCalendarBoundaries() {
        val previousMonth = BotLivePeriods.parse("下载上个月的销售报表", receipt, zone)
        assertEquals(range("2026-12-01", "2027-01-01"), previousMonth)
        assertEquals(Instant.parse("2026-11-30T16:00:00Z"), previousMonth?.startInstant)
        assertEquals(Instant.parse("2026-12-31T16:00:00Z"), previousMonth?.endInstant)
        assertEquals(range("2027-01-01", "2027-02-01"), BotLivePeriods.parse("本月", receipt, zone))
        assertEquals(range("2026-12-21", "2026-12-28"), BotLivePeriods.parse("Use last week's data", receipt, zone))
        assertEquals(range("2026-12-28", "2027-01-04"), BotLivePeriods.parse("本週", receipt, zone))
        assertEquals(range("2026-12-31", "2027-01-01"), BotLivePeriods.parse("昨天", receipt, zone))
    }

    @Test
    fun weekContainingDaylightSavingUsesLocalMidnightAtEachEnd() {
        val newYork = ZoneId.of("America/New_York")
        val springForward = Clock.fixed(Instant.parse("2026-03-08T18:00:00Z"), ZoneOffset.UTC)
        val week = requireNotNull(BotLivePeriods.parse("this week", springForward, newYork))
        assertEquals(LocalDate.parse("2026-03-02"), week.startInclusive)
        assertEquals(LocalDate.parse("2026-03-09"), week.endExclusive)
        assertEquals(Duration.ofHours(167), Duration.between(week.startInstant, week.endInstant))
    }

    @Test
    fun ambiguousNegatedAndQuotedDatesDoNotFixAScope() {
        val inputs = listOf(
            "上周和本月",
            "不要用上月",
            "不要用“上月”",
            "not last month",
            "since last week",
            "this month to date",
            "网页显示上周",
            "如果有上周的数据，先用上周",
        )
        for (text in inputs) {
            assertNull(text, BotLivePeriods.parse(text, receipt, zone))
        }
        assertEquals(range("2026-12-21", "2026-12-28"), BotLivePeriods.parse("不是上月，改用上周", receipt, zone))
        assertEquals(range("2026-12-01", "2027-01-01"), BotLivePeriods.parse("先月", receipt, zone))
        assertEquals(range("2027-01-01", "2027-02-01"), BotLivePeriods.parse("ce mois-ci", receipt, zone))
    }

    @Test
    fun sequentialCorrectionsKeepUnchangedDimensionsAndExistingRestrictions() {
        val start = BotLiveScopeState(task.taskId)
        val stopped = apply(start, 1, "先别下载，别提交")
        val firstScope = apply(stopped, 2, "只查华东，用上周的数据")
        val corrected = apply(firstScope, 3, "改成华北")
        val resumed = apply(corrected, 4, "继续任务")

        assertEquals(4L, resumed.lastAppliedSequence)
        assertEquals("华北", resumed.values[BotLiveScopeField.REGION])
        assertEquals("上周", resumed.values[BotLiveScopeField.PERIOD])
        assertEquals(range("2026-12-21", "2026-12-28"), resumed.dateRange)
        assertTrue(resumed.blockDownload)
        assertTrue(resumed.blockSubmission)
        assertEquals(BotLiveScopeUpdate.Unresolved, resumed.apply(5, parse("可以下载了"), receipt, zone))
        assertEquals(BotLiveScopeUpdate.Unresolved, resumed.apply(5, parse("取消下载限制"), receipt, zone))
    }

    @Test
    fun latestAmendmentForTheSameDimensionWinsInOriginalOrder() {
        val initial = BotLiveScopeState(task.taskId)
        val withinMessage = apply(initial, 1, "只查华东，只查华北，只查华东，只看汇总")
        assertEquals("华东", withinMessage.values[BotLiveScopeField.REGION])
        assertTrue(withinMessage.blockDownload)
        assertFalse(withinMessage.blockSubmission)
        assertEquals(BotLiveScopeUpdate.Stale, withinMessage.apply(1, parse("只查华东"), receipt, zone))
        assertEquals(BotLiveScopeUpdate.Unresolved, withinMessage.apply(2, parse("改那个"), receipt, zone))
        val wrongTarget = parse("改成华南").copy(targetTaskId = "wrong-task")
        assertEquals(BotLiveScopeUpdate.Unresolved, withinMessage.apply(2, wrongTarget, receipt, zone))
    }

    @Test
    fun overlappingWritesCannotSkipAnEarlierRestriction() {
        val workers = Executors.newFixedThreadPool(2)
        val stop = parse("先别下载")
        val amend = parse("只要华东")
        try {
            assertEquals(BotLiveScopeUpdate.OutOfOrder, BotLiveScopeState(task.taskId).apply(2, amend, receipt, zone))
            repeat(100) {
                val state = AtomicReference(BotLiveScopeState(task.taskId))
                val start = CountDownLatch(1)
                val first = workers.submit<Boolean> {
                    check(start.await(5, TimeUnit.SECONDS))
                    val snapshot = state.get()
                    val update = snapshot.apply(1, stop, receipt, zone) as? BotLiveScopeUpdate.Applied
                    update != null && state.compareAndSet(snapshot, update.state)
                }
                val second = workers.submit<Boolean> {
                    check(start.await(5, TimeUnit.SECONDS))
                    val snapshot = state.get()
                    val update = snapshot.apply(2, amend, receipt, zone)
                    when (update) {
                        is BotLiveScopeUpdate.Applied -> state.compareAndSet(snapshot, update.state)
                        BotLiveScopeUpdate.OutOfOrder -> false
                        BotLiveScopeUpdate.Stale, BotLiveScopeUpdate.Unresolved -> error("Unexpected control receipt")
                    }
                }
                start.countDown()
                assertTrue(first.get(5, TimeUnit.SECONDS))
                val result = if (second.get(5, TimeUnit.SECONDS)) state.get() else apply(state.get(), 2, "只要华东")
                assertEquals(2L, result.lastAppliedSequence)
                assertEquals("华东", result.values[BotLiveScopeField.REGION])
                assertTrue(result.blockDownload)
                assertEquals(BotLiveScopeUpdate.Stale, result.apply(1, stop, receipt, zone))
            }
        } finally {
            workers.shutdownNow()
        }
    }

    private fun parse(text: String) = BotLiveIntents.parse(text, listOf(task))

    private fun apply(state: BotLiveScopeState, sequence: Long, text: String): BotLiveScopeState {
        val update = state.apply(sequence, parse(text), receipt, zone)
        return requireNotNull(update as? BotLiveScopeUpdate.Applied).state
    }

    private fun range(start: String, end: String) = BotLiveDateRange(LocalDate.parse(start), LocalDate.parse(end), zone)
}
