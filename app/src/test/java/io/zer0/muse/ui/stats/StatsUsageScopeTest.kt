package io.zer0.muse.ui.stats

import io.zer0.muse.data.stats.UsageByDay
import io.zer0.muse.data.stats.UsageByModel
import io.zer0.muse.data.stats.UsageBySource
import io.zer0.muse.data.stats.UsageRecordDao
import io.zer0.muse.data.stats.UsageRecordEntity
import io.zer0.muse.data.stats.UsageSource
import io.zer0.muse.data.stats.UsageTotals
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * 统计页用量口径：时间范围真的作用到用量与后台明细，跨日边界正确，
 * 旧数据/空范围不报假 0。
 */
class StatsUsageScopeTest {

    private val zone = ZoneId.of("Asia/Shanghai")

    /** 2026-12-18 是周五；本周一为 12-14，12-13 属于上一周。 */
    private val today = LocalDate.of(2026, 12, 18)

    private fun at(day: LocalDate, time: LocalTime = LocalTime.NOON): Long =
        day.atTime(time).atZone(zone).toInstant().toEpochMilli()

    private class FakeUsageDao(private val zone: ZoneId) : UsageRecordDao {
        val records = mutableListOf<UsageRecordEntity>()

        private fun base(record: UsageRecordEntity): String = record.source.substringBefore('|')

        override suspend fun insert(record: UsageRecordEntity) {
            records += record
        }

        override suspend fun insertAll(records: List<UsageRecordEntity>) {
            this.records += records
        }

        override suspend fun totalsSince(sinceMs: Long): UsageTotals {
            val rows = records.filter { it.createdAt >= sinceMs }
            val latencies = rows.map { it.firstTokenMs }.filter { it > 0 }
            return UsageTotals(
                requests = rows.size,
                promptTokens = rows.sumOf { it.promptTokens.toLong() },
                completionTokens = rows.sumOf { it.completionTokens.toLong() },
                reasoningTokens = rows.sumOf { it.reasoningTokens.toLong() },
                cachedTokens = rows.sumOf { it.cachedTokens.toLong() },
                cacheWriteTokens = rows.sumOf { it.cacheWriteTokens.toLong() },
                avgFirstTokenMs = if (latencies.isEmpty()) 0L else latencies.sum() / latencies.size,
            )
        }

        override suspend fun bySourceSince(sinceMs: Long): List<UsageBySource> =
            records.filter { it.createdAt >= sinceMs }
                .groupBy { base(it) }
                .map { (source, rows) ->
                    UsageBySource(
                        source = source,
                        requests = rows.size,
                        promptTokens = rows.sumOf { it.promptTokens.toLong() },
                        completionTokens = rows.sumOf { it.completionTokens.toLong() },
                    )
                }
                .sortedByDescending { it.requests }

        override suspend fun topModelsSince(sinceMs: Long, limit: Int): List<UsageByModel> =
            records.filter { it.createdAt >= sinceMs && it.modelId.isNotBlank() }
                .groupBy { it.modelId }
                .map { (modelId, rows) ->
                    UsageByModel(
                        modelId = modelId,
                        requests = rows.size,
                        totalTokens = rows.sumOf { (it.promptTokens + it.completionTokens).toLong() },
                    )
                }
                .sortedByDescending { it.totalTokens }
                .take(limit)

        override suspend fun byDaySince(sinceMs: Long): List<UsageByDay> =
            records.filter { it.createdAt >= sinceMs }
                .groupBy { record ->
                    java.time.Instant.ofEpochMilli(record.createdAt).atZone(zone).toLocalDate().toString()
                }
                .map { (day, rows) ->
                    UsageByDay(
                        day = day,
                        requests = rows.size,
                        totalTokens = rows.sumOf { (it.promptTokens + it.completionTokens).toLong() },
                    )
                }
                .sortedBy { it.day }

        override suspend fun recentBackground(limit: Int): List<UsageRecordEntity> =
            records.filter { base(it) != UsageSource.CHAT }
                .sortedByDescending { it.createdAt }
                .take(limit)

        override suspend fun deleteBefore(beforeMs: Long): Int = 0

        override suspend fun count(): Int = records.size
    }

    private suspend fun fixture(): FakeUsageDao {
        val dao = FakeUsageDao(zone)
        // 上个月旧数据（只有它能区分「本月」与「全部时间」）
        dao.records += UsageRecordEntity(
            createdAt = at(LocalDate.of(2026, 11, 30)),
            source = UsageSource.CHAT,
            modelId = "m-nov",
            promptTokens = 1,
            completionTokens = 1,
        )
        // 上周日（跨周边界）
        dao.records += UsageRecordEntity(
            createdAt = at(LocalDate.of(2026, 12, 13)),
            source = UsageSource.CHAT,
            modelId = "m-last-week",
            promptTokens = 10,
            completionTokens = 1,
        )
        // 本周三（旧数据：没有首字延迟/缓存列）
        dao.records += UsageRecordEntity(
            createdAt = at(LocalDate.of(2026, 12, 16)),
            source = UsageSource.CHAT,
            modelId = "m-old",
            promptTokens = 100,
            completionTokens = 10,
        )
        // 昨天 23:59:59.999（跨日边界外侧）
        dao.records += UsageRecordEntity(
            createdAt = at(LocalDate.of(2026, 12, 17), LocalTime.of(23, 59, 59, 999_000_000)),
            source = UsageSource.CHAT,
            modelId = "m-y",
            promptTokens = 200,
            completionTokens = 20,
            cachedTokens = 30,
            cacheWriteTokens = 5,
            firstTokenMs = 400,
        )
        // 昨天上午的后台任务
        dao.records += UsageRecordEntity(
            createdAt = at(LocalDate.of(2026, 12, 17), LocalTime.of(10, 0)),
            source = UsageSource.TITLE + "|retry=2",
            modelId = "m-bg",
            promptTokens = 50,
            completionTokens = 5,
        )
        // 今天零点整（跨日边界内侧）
        dao.records += UsageRecordEntity(
            createdAt = at(LocalDate.of(2026, 12, 18), LocalTime.MIDNIGHT),
            source = UsageSource.CHAT,
            modelId = "m-t",
            promptTokens = 300,
            completionTokens = 30,
            cachedTokens = 40,
            cacheWriteTokens = 7,
            firstTokenMs = 800,
        )
        // 今天中午的后台任务
        dao.records += UsageRecordEntity(
            createdAt = at(LocalDate.of(2026, 12, 18), LocalTime.of(12, 0)),
            source = UsageSource.MEMORY,
            modelId = "m-mem",
            promptTokens = 60,
            completionTokens = 6,
        )
        return dao
    }

    @Test
    fun `range start is local midnight of the configured day`() {
        assertEquals(0L, StatsUsageScope.sinceMs(StatsTimeRange.ALL_TIME, today, zone))
        assertEquals(
            at(LocalDate.of(2026, 12, 18), LocalTime.MIDNIGHT),
            StatsUsageScope.sinceMs(StatsTimeRange.TODAY, today, zone),
        )
        assertEquals(
            at(LocalDate.of(2026, 12, 14), LocalTime.MIDNIGHT),
            StatsUsageScope.sinceMs(StatsTimeRange.THIS_WEEK, today, zone),
        )
        assertEquals(
            at(LocalDate.of(2026, 12, 1), LocalTime.MIDNIGHT),
            StatsUsageScope.sinceMs(StatsTimeRange.THIS_MONTH, today, zone),
        )
    }

    @Test
    fun `today only counts today across the midnight boundary`() = runTest {
        val dao = fixture()
        val todaySlice = StatsUsageScope.load(dao, StatsTimeRange.TODAY, today, zone) { _, _ -> null }

        assertEquals(2, todaySlice.requests)
        assertEquals(360L, todaySlice.promptTokens)
        assertEquals(36L, todaySlice.completionTokens)
        assertEquals(40L, todaySlice.cachedTokens)
        assertEquals(7L, todaySlice.cacheWriteTokens)
        assertEquals(800L, todaySlice.avgFirstTokenMs)
        assertEquals(listOf("2026-12-18"), todaySlice.byDay.map { it.day })
        assertEquals(setOf(UsageSource.CHAT, UsageSource.MEMORY), todaySlice.bySource.map { it.source }.toSet())
        assertEquals(listOf("m-t", "m-mem"), todaySlice.topModels.map { it.modelId })
        // 后台明细只保留今天中午的那条，昨天的 title 不混进来
        assertEquals(1, todaySlice.backgroundDetails.size)
        assertEquals(UsageSource.MEMORY, todaySlice.backgroundDetails.single().purpose)
    }

    @Test
    fun `week and month windows include earlier days but not old data`() = runTest {
        val dao = fixture()

        val week = StatsUsageScope.load(dao, StatsTimeRange.THIS_WEEK, today, zone) { _, _ -> null }
        assertEquals(5, week.requests)
        assertEquals(710L, week.promptTokens)
        assertEquals(71L, week.completionTokens)
        assertEquals(600L, week.avgFirstTokenMs)
        assertEquals(listOf("2026-12-16", "2026-12-17", "2026-12-18"), week.byDay.map { it.day })
        assertEquals(2, week.backgroundDetails.size)
        assertTrue(week.backgroundDetails.none { it.purpose == UsageSource.TITLE && it.attemptIndex != 2 })

        val month = StatsUsageScope.load(dao, StatsTimeRange.THIS_MONTH, today, zone) { _, _ -> null }
        // 本月包含 12-13（周日，上一周但在本月），不包含 11-30
        assertEquals(6, month.requests)
        assertEquals(720L, month.promptTokens)
        assertEquals(72L, month.completionTokens)
    }

    @Test
    fun `all time keeps old records unchanged`() = runTest {
        val dao = fixture()
        val all = StatsUsageScope.load(dao, StatsTimeRange.ALL_TIME, today, zone) { _, _ -> null }

        assertEquals(7, all.requests)
        assertEquals(721L, all.promptTokens)
        assertEquals(73L, all.completionTokens)
        assertEquals(
            listOf("2026-11-30", "2026-12-13", "2026-12-16", "2026-12-17", "2026-12-18"),
            all.byDay.map { it.day },
        )
        // 旧记录首字延迟为 0，不参与平均
        assertEquals(600L, all.avgFirstTokenMs)
    }

    @Test
    fun `old data with no records in range reports nothing instead of zeros`() = runTest {
        val dao = fixture()
        // 12-20 当天没有任何记录（数据结束于 12-18）
        val laterToday = LocalDate.of(2026, 12, 20)
        val slice = StatsUsageScope.load(dao, StatsTimeRange.TODAY, laterToday, zone) { _, _ -> null }

        assertEquals(0, slice.requests)
        assertEquals(0L, slice.promptTokens)
        assertEquals(0L, slice.avgFirstTokenMs)
        assertTrue(slice.bySource.isEmpty())
        assertTrue(slice.topModels.isEmpty())
        assertTrue(slice.byDay.isEmpty())
        assertTrue(slice.backgroundDetails.isEmpty())

        val rows = StatsUsageScope.presentation(
            requests = slice.requests,
            cachedTokens = slice.cachedTokens,
            cacheWriteTokens = slice.cacheWriteTokens,
            avgFirstTokenMs = slice.avgFirstTokenMs,
            bySource = slice.bySource,
            topModels = slice.topModels,
            byDay = slice.byDay,
        )
        assertFalse(rows.hasRecords)
        assertNull(rows.cacheReadTokens)
        assertNull(rows.cacheWriteTokens)
        assertNull(rows.avgFirstTokenMs)
        assertTrue(rows.sources.isEmpty())
        assertTrue(rows.topModels.isEmpty())
        assertTrue(rows.days.isEmpty())
    }

    @Test
    fun `presentation hides missing latency and collapses long day lists`() {
        val oldOnly = StatsUsageScope.presentation(
            requests = 2,
            cachedTokens = 0L,
            cacheWriteTokens = 0L,
            avgFirstTokenMs = 0L,
            bySource = listOf(UsageBySource(UsageSource.CHAT, 2, 100L, 10L)),
            topModels = listOf(UsageByModel("m-1", 2, 110L)),
            byDay = listOf(UsageByDay("2026-12-18", 2, 110L)),
        )
        assertTrue(oldOnly.hasRecords)
        assertNull("旧数据未记录首字延迟，不能显示 0 毫秒", oldOnly.avgFirstTokenMs)
        assertEquals(110L, oldOnly.sources.single().tokens)
        assertEquals(110L, oldOnly.topModels.single().tokens)
        assertEquals(1, oldOnly.dayCount)

        val days = (1..9).map { UsageByDay("2026-12-0$it", 1, 10L * it) }
        val many = StatsUsageScope.presentation(
            requests = 9,
            cachedTokens = 12L,
            cacheWriteTokens = 3L,
            avgFirstTokenMs = 250L,
            bySource = emptyList(),
            topModels = emptyList(),
            byDay = days,
        )
        assertEquals(9, many.dayCount)
        assertEquals(StatsUsageScope.RECENT_DAY_LIMIT, many.days.size)
        assertEquals("2026-12-09", many.days.first().day)
        assertEquals(250L, many.avgFirstTokenMs)
        assertEquals(12L, many.cacheReadTokens)
        assertEquals(3L, many.cacheWriteTokens)
    }
}
