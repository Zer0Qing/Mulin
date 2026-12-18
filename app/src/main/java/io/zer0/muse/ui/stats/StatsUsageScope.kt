package io.zer0.muse.ui.stats

import io.zer0.muse.data.memory.BackgroundUsageDetail
import io.zer0.muse.data.memory.backgroundUsageDetails
import io.zer0.muse.data.routing.UtilityModelHealth
import io.zer0.muse.data.stats.UsageByDay
import io.zer0.muse.data.stats.UsageByModel
import io.zer0.muse.data.stats.UsageBySource
import io.zer0.muse.data.stats.UsageRecordDao
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/** 某一时间范围内查到的用量切片（总计、来源、模型、按天、后台明细）。 */
internal data class StatsUsageSlice(
    val requests: Int = 0,
    val promptTokens: Long = 0,
    val completionTokens: Long = 0,
    val reasoningTokens: Long = 0,
    val cachedTokens: Long = 0,
    val cacheWriteTokens: Long = 0,
    val avgFirstTokenMs: Long = 0,
    val bySource: List<UsageBySource> = emptyList(),
    val topModels: List<UsageByModel> = emptyList(),
    val byDay: List<UsageByDay> = emptyList(),
    val backgroundDetails: List<BackgroundUsageDetail> = emptyList(),
)

internal data class StatsUsageSourceRow(val source: String, val requests: Int, val tokens: Long)

internal data class StatsUsageModelRow(val modelId: String, val requests: Int, val tokens: Long)

internal data class StatsUsageDayRow(val day: String, val requests: Int, val tokens: Long)

/**
 * 展示层用量维度。
 *
 * [hasRecords] 为 false 时所有数值为 null / 空列表：没有记录就不展示 0，
 * 旧记录没写的列（如首字延迟 0）也按无数据处理。
 */
internal data class StatsUsageRows(
    val hasRecords: Boolean,
    val requests: Int,
    val cacheReadTokens: Long?,
    val cacheWriteTokens: Long?,
    val avgFirstTokenMs: Long?,
    val sources: List<StatsUsageSourceRow>,
    val topModels: List<StatsUsageModelRow>,
    val days: List<StatsUsageDayRow>,
    val dayCount: Int,
)

/**
 * 统计页用量口径：范围起点（本地零点）与按范围查询、展示行组装。
 *
 * 范围结束一律是「今天结束」（明天零点），因此 DAO 只按起点过滤即覆盖整个范围；
 * 范围里的日期不一定是今天（跨日、旧数据），组装时不对日期做「必须是今天」的假设。
 */
internal object StatsUsageScope {
    const val TOP_MODEL_LIMIT = 8
    const val BACKGROUND_LIMIT = 20
    const val RECENT_DAY_LIMIT = 7

    fun startOfDayMs(day: LocalDate, zone: ZoneId): Long =
        day.atStartOfDay(zone).toInstant().toEpochMilli()

    /** 所选范围的下界（含）；全部时间为 0（不限起点）。 */
    fun sinceMs(range: StatsTimeRange, today: LocalDate, zone: ZoneId): Long = when (range) {
        StatsTimeRange.ALL_TIME -> 0L
        StatsTimeRange.THIS_MONTH -> startOfDayMs(today.withDayOfMonth(1), zone)
        StatsTimeRange.THIS_WEEK -> startOfDayMs(today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)), zone)
        StatsTimeRange.TODAY -> startOfDayMs(today, zone)
    }

    /**
     * 按范围查用量。
     *
     * 后台明细复用既有 [UsageRecordDao.recentBackground]（按时间倒序）：全局最新的 N 条按
     * 起点过滤后就是范围内最新的 N 条，不会把范围外记录算进来。
     */
    suspend fun load(
        dao: UsageRecordDao,
        range: StatsTimeRange,
        today: LocalDate,
        zone: ZoneId,
        failureLookup: (String, String) -> String? = { providerId, modelId ->
            UtilityModelHealth.lastFor(providerId, modelId)?.message
        },
    ): StatsUsageSlice {
        val startMs = sinceMs(range, today, zone)
        val totals = dao.totalsSince(startMs)
        val requests = totals?.requests ?: 0
        val backgroundRecords = dao.recentBackground(BACKGROUND_LIMIT).filter { it.createdAt >= startMs }
        return if (requests <= 0) {
            StatsUsageSlice(
                backgroundDetails = if (backgroundRecords.isEmpty()) {
                    emptyList()
                } else {
                    backgroundUsageDetails(backgroundRecords, BACKGROUND_LIMIT, failureLookup)
                },
            )
        } else {
            StatsUsageSlice(
                requests = requests,
                promptTokens = totals?.promptTokens ?: 0L,
                completionTokens = totals?.completionTokens ?: 0L,
                reasoningTokens = totals?.reasoningTokens ?: 0L,
                cachedTokens = totals?.cachedTokens ?: 0L,
                cacheWriteTokens = totals?.cacheWriteTokens ?: 0L,
                avgFirstTokenMs = totals?.avgFirstTokenMs ?: 0L,
                bySource = dao.bySourceSince(startMs),
                topModels = dao.topModelsSince(startMs, TOP_MODEL_LIMIT),
                byDay = dao.byDaySince(startMs),
                backgroundDetails = if (backgroundRecords.isEmpty()) {
                    emptyList()
                } else {
                    backgroundUsageDetails(backgroundRecords, BACKGROUND_LIMIT, failureLookup)
                },
            )
        }
    }

    /** 把已聚合的用量维度组装成展示行；无记录时不给任何 0 值。 */
    fun presentation(
        requests: Int,
        cachedTokens: Long,
        cacheWriteTokens: Long,
        avgFirstTokenMs: Long,
        bySource: List<UsageBySource>,
        topModels: List<UsageByModel>,
        byDay: List<UsageByDay>,
    ): StatsUsageRows {
        if (requests <= 0) {
            return StatsUsageRows(
                hasRecords = false,
                requests = 0,
                cacheReadTokens = null,
                cacheWriteTokens = null,
                avgFirstTokenMs = null,
                sources = emptyList(),
                topModels = emptyList(),
                days = emptyList(),
                dayCount = 0,
            )
        }
        return StatsUsageRows(
            hasRecords = true,
            requests = requests,
            cacheReadTokens = cachedTokens,
            cacheWriteTokens = cacheWriteTokens,
            // 0 表示旧记录没有记首字延迟，不当成「0 毫秒」展示。
            avgFirstTokenMs = avgFirstTokenMs.takeIf { it > 0 },
            sources = bySource.map { StatsUsageSourceRow(it.source, it.requests, it.promptTokens + it.completionTokens) },
            topModels = topModels.map { StatsUsageModelRow(it.modelId, it.requests, it.totalTokens) },
            days = byDay.sortedByDescending { it.day }
                .take(RECENT_DAY_LIMIT)
                .map { StatsUsageDayRow(it.day, it.requests, it.totalTokens) },
            dayCount = byDay.size,
        )
    }
}
