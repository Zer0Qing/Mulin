package io.zer0.muse.ui.stats

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.zer0.ai.core.ProviderConfig
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.MessageDao
import io.zer0.muse.data.session.SessionDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlin.coroutines.CoroutineContext

/**
 * v1.104 U8: 统计页时间范围筛选枚举。
 *
 *  - [ALL_TIME]:全部历史(默认)
 *  - [THIS_MONTH]:本月 1 日 00:00 起
 *  - [THIS_WEEK]:本周一 00:00 起
 *  - [TODAY]:今日 00:00 起
 *
 * 概览卡片(总数 / AI 回复 / 用户消息 / 平均每日 / 最活跃 / 每周趋势)响应筛选;
 * 图表卡片(模型/助手/小时/Top 会话/热力图)保持全量历史,以保证趋势完整性。
 */
enum class StatsTimeRange {
    ALL_TIME,
    THIS_MONTH,
    THIS_WEEK,
    TODAY,
}

internal class StatsRefresh(private val scope: CoroutineScope) {
    private var job: Job? = null

    fun <T> launch(load: suspend () -> T, publish: (T) -> Unit, onFailure: (Exception) -> Unit) {
        job?.cancel()
        job = scope.launch {
            try {
                val result = load()
                ensureActive()
                publish(result)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                ensureActive()
                onFailure(failure)
            }
        }
    }
}

class StatsViewModel(
    application: Application,
    private val messageDao: MessageDao,
    private val sessionDao: SessionDao,
    private val settingsRepository: SettingsRepository,
    private val assistantRepository: AssistantRepository,
) : AndroidViewModel(application) {

    data class StatsUiState(
        val isLoading: Boolean = true,
        val hasLoaded: Boolean = false,
        val hasLibraryData: Boolean = false,
        val loadFailed: Boolean = false,
        /** v1.104 U8: 当前时间范围筛选(默认全部历史)。 */
        val timeRange: StatsTimeRange = StatsTimeRange.ALL_TIME,
        /** 每日 user 消息数,key = LocalDate(yyyy-MM-dd),value = 消息数(热力图用)。 */
        val messagesPerDay: Map<LocalDate, Int> = emptyMap(),
        /** 总对话数(查 SessionDao.count())。 */
        val totalSessions: Int = 0,
        /** 总消息数(全部角色消息)。 */
        val totalMessages: Int = 0,
        /** AI 回复数(ASSISTANT 角色)。 */
        val totalAiMessages: Int = 0,
        /** 用户消息数(USER 角色,与热力图数据源一致)。 */
        val totalUserMessages: Int = 0,
        /** 最活跃的一天(USER 消息数最多)。 */
        val mostActiveDay: Pair<LocalDate, Int>? = null,
        /** 连续活跃天数(从今天往回数,有 user 消息的连续天数)。 */
        val streakDays: Int = 0,
        /** 平均每日消息数(总消息 / 自首条消息至今的天数,含首尾)。 */
        val avgMessagesPerDay: Double = 0.0,
        /** 本周消息数(本周一 00:00 起的全部消息)。 */
        val messagesThisWeek: Int = 0,
        /** 本月消息数(本月 1 日 00:00 起的全部消息)。 */
        val messagesThisMonth: Int = 0,
        /** v1.0.30: 累计接收字符数（ASSISTANT 消息，≈ token 估算）。 */
        val totalCharsReceived: Long = 0,
        /** 最近 7 天每日消息数(用于每周趋势柱状图, oldest → today)。 */
        val weeklyTrend: List<Pair<LocalDate, Int>> = emptyList(),

        // ── 用量统计（来自 usage_records，不再遍历消息解 JSON）──
        /** 当前时间范围内的请求次数。 */
        val usageRequests: Int = 0,
        /** 输入 token 合计。 */
        val usagePromptTokens: Long = 0,
        /** 输出 token 合计（已含 reasoning）。 */
        val usageCompletionTokens: Long = 0,
        /** 推理 token 合计（仅展示）。 */
        val usageReasoningTokens: Long = 0,
        /** 缓存**读取** token 合计（仅展示）。 */
        val usageCachedTokens: Long = 0,
        /** 缓存**写入** token 合计（仅展示）。与读取分列：两者单价不同，不合并成一个「缓存」数。 */
        val usageCacheWriteTokens: Long = 0,
        /** 平均首字延迟（毫秒）；0 = 无数据。这是用户感知快慢最直接的指标。 */
        val avgFirstTokenMs: Long = 0,
        /** 按来源拆分（对话/压缩/标题/翻译/记忆/OCR…）。 */
        val usageBySource: List<io.zer0.muse.data.stats.UsageBySource> = emptyList(),
        /** 模型排行（按总 token 降序）。 */
        val usageTopModels: List<io.zer0.muse.data.stats.UsageByModel> = emptyList(),
        /** 按天用量趋势。 */
        val usageByDay: List<io.zer0.muse.data.stats.UsageByDay> = emptyList(),
        /** 后台任务用量明细（用途/时间/来源/费用口径），不含前台对话；随所选时间范围过滤。 */
        val backgroundUsageDetails: List<io.zer0.muse.data.memory.BackgroundUsageDetail> = emptyList(),
        /** 全时段是否存在过用量记录；范围切换后范围里为空也不该把整页判成空态。 */
        val hasAnyUsage: Boolean = false,
        /** v0.47: 按模型使用占比(环形图),按数量降序。 */
        val modelCounts: List<ModelUsage> = emptyList(),
        /** v0.47: 按助手使用占比(横向条形图),按数量降序。 */
        val assistantCounts: List<AssistantUsage> = emptyList(),
        /** v0.47: 按小时活跃分布(24 元素,索引 0-23 对应小时)。 */
        val hourlyDistribution: List<Int> = emptyList(),
        /** v0.47: Top 10 活跃会话(按消息数降序)。 */
        val topSessions: List<TopSessionInfo> = emptyList(),
        val requestedRange: StatsTimeRange? = null,
    )

    /** v0.47: 模型使用占比单项(显示名 + 数量 + 百分比)。 */
    data class ModelUsage(
        val modelName: String,
        val count: Int,
        val percentage: Float,
    )

    /** v0.47: 助手使用占比单项(显示名 + 数量)。 */
    data class AssistantUsage(
        val assistantName: String,
        val count: Int,
    )

    /** v0.47: Top 活跃会话单项(标题 + 消息数)。 */
    data class TopSessionInfo(
        val sessionId: String,
        val title: String,
        val count: Int,
    )

    /** 从 DAO 一次性拉取的原始数据(在 IO 线程内填充)。 */
    private class RawStats(
        val userTimestamps: List<Long>,
        val assistantTimestamps: List<Long>,
        val allTimestamps: List<Long>,
        val sessionCount: Int,
    )

    /** v0.47: 扩展原始数据(4 个新统计维度的 DAO 结果)。 */
    private class RawExtendedStats(
        val modelCounts: List<io.zer0.muse.data.session.ModelCount>,
        val assistantCounts: List<io.zer0.muse.data.session.AssistantCount>,
        val hourCounts: List<io.zer0.muse.data.session.HourCount>,
        val topSessions: List<io.zer0.muse.data.session.SessionMessageCount>,
        /** v1.0.30: ASSISTANT 消息累计字符数。 */
        val totalAssistantChars: Long,
    )

    private data class StatsSnapshot(
        val today: LocalDate,
        val zone: ZoneId,
        val allPerDay: Map<LocalDate, Int>,
        val assistantPerDay: Map<LocalDate, Int>,
        val baseline: StatsUiState,
    )

    private val _state = MutableStateFlow(StatsUiState())
    val state: StateFlow<StatsUiState> = _state.asStateFlow()
    private val refresh = StatsRefresh(viewModelScope)
    private var snapshot: StatsSnapshot? = null

    init {
        loadStats()
    }

    fun setTimeRange(range: StatsTimeRange) {
        val current = _state.value
        if ((current.requestedRange ?: current.timeRange) != range || current.loadFailed) refreshStats(range)
    }

    fun loadStats() {
        snapshot = null
        val current = _state.value
        refreshStats(current.requestedRange ?: current.timeRange)
    }

    private fun refreshStats(range: StatsTimeRange) {
        // 保留上次成功结果的时段，只有同一次查询的标签和数字可以共同发布。
        _state.update { it.copy(requestedRange = range, isLoading = true, loadFailed = false) }
        val cached = snapshot
        refresh.launch(
            load = {
                val zone = ZoneId.systemDefault()
                val today = LocalDate.now(zone)
                val current = cached?.takeIf { it.today == today && it.zone == zone }
                    ?: loadSnapshot(today, zone)
                // 用量与后台明细跟所选范围走：每次切换范围都按范围内起点重新聚合。
                val usage = withContext(Dispatchers.IO) {
                    StatsUsageScope.load(usageDao(), range, today, zone)
                }
                current to withContext(Dispatchers.Default) { current.forRange(range, usage) }
            },
            publish = { (current, result) ->
                snapshot = current
                _state.value = result
            },
            onFailure = { failure ->
                Logger.w("StatsViewModel", "Could not load usage statistics", failure)
                _state.update { it.copy(isLoading = false, loadFailed = true) }
            },
        )
    }

    private suspend fun loadSnapshot(today: LocalDate, zone: ZoneId): StatsSnapshot {
        data class IoResult(
            val raw: RawStats,
            val ext: RawExtendedStats,
            val providers: List<ProviderConfig>,
            val assistantNames: Map<String, String>,
            val sessionTitles: Map<String, String>,
            /** 用量表里是否已有任何记录（全时段，与范围无关）。 */
            val hasAnyUsage: Boolean,
        )

        val io = withContext(Dispatchers.IO) {
            val userTs = messageDao.getAllUserMessageTimestamps()
            val assistantTs = messageDao.getAllAssistantMessageTimestamps()
            val allTs = messageDao.getAllMessageTimestamps()
            val sessions = sessionDao.count()
            val raw = RawStats(userTs, assistantTs, allTs, sessions)

            // v0.47: 拉取 4 个新统计维度(保持全量,不响应 timeRange — 图表卡片用)
            val modelCounts = messageDao.countByModel()
            val assistantCounts = messageDao.countByAssistant()
            val hourCounts = messageDao.countByHour()
            val topSessions = messageDao.topSessionsByMessageCount(10)
            val totalAssistantChars = messageDao.sumAssistantContentLength()
            val ext = RawExtendedStats(modelCounts, assistantCounts, hourCounts, topSessions, totalAssistantChars)

            // 反查名称用:providers(含 model 列表)+ 助手名映射
            val providers = settingsRepository.providersFlow.first()
            val assistantNames = assistantRepository.getAll().associate { it.id to it.name }

            // 反查 Top 会话标题(sessionDao.getById 是 suspend,在 IO 内顺序调用,最多 10 次无 N+1 顾虑)
            val sessionTitles = ext.topSessions.associate { it.sessionId to (sessionDao.getById(it.sessionId)?.title ?: "") }

            val hasAnyUsage = usageDao().count() > 0

            IoResult(raw, ext, providers, assistantNames, sessionTitles, hasAnyUsage)
        }

        return withContext(Dispatchers.Default) {
            val raw = io.raw
            val coroutineContext = currentCoroutineContext()
            val userPerDay = dailyCounts(raw.userTimestamps, zone, coroutineContext)
            val allPerDay = dailyCounts(raw.allTimestamps, zone, coroutineContext)
            val assistantPerDay = dailyCounts(raw.assistantTimestamps, zone, coroutineContext)

            // ── v0.47: 组装 4 个新统计维度(保持全量) ──

            // 模型使用占比:反查 providers 得到 "供应商 / 模型名",反查失败显示 modelId
            val modelNameById = buildMap {
                io.providers.forEach { provider ->
                    provider.models.forEach { model ->
                        put(model.id, "${provider.displayName} / ${model.name}")
                    }
                }
            }
            val modelTotal = io.ext.modelCounts.sumOf { it.cnt }
            val modelUsages = io.ext.modelCounts
                .sortedByDescending { it.cnt }
                .map { mc ->
                    val name = modelNameById[mc.modelId]
                        ?: mc.modelId.ifBlank { getApplication<Application>().getString(R.string.stats_unknown_model) }
                    val pct = if (modelTotal > 0) mc.cnt.toFloat() / modelTotal else 0f
                    ModelUsage(modelName = name, count = mc.cnt, percentage = pct)
                }

            // 助手使用占比:反查 assistantNames,失败显示 "默认助手"
            val assistantUsages = io.ext.assistantCounts
                .sortedByDescending { it.cnt }
                .map { ac ->
                    AssistantUsage(
                        assistantName =
                        io.assistantNames[ac.assistantId]
                            ?: getApplication<Application>()
                                .getString(R.string.stats_default_assistant),
                        count = ac.cnt,
                    )
                }

            // 小时活跃分布:补齐 0-23 共 24 个槽位,缺失的补 0
            val hourlyArray = IntArray(24)
            io.ext.hourCounts.forEach { hc ->
                val hour = hc.hour.toIntOrNull() ?: return@forEach
                if (hour in 0..23) hourlyArray[hour] = hc.cnt
            }
            val hourlyDistribution = hourlyArray.toList()

            // Top 10 活跃会话:反查标题,失败显示 "已删除会话"
            val topSessionInfos = io.ext.topSessions.map { smc ->
                TopSessionInfo(
                    sessionId = smc.sessionId,
                    title =
                    io.sessionTitles[smc.sessionId]?.ifBlank { null }
                        ?: getApplication<Application>()
                            .getString(R.string.stats_deleted_session),
                    count = smc.cnt,
                )
            }

            val baseline = StatsUiState(
                isLoading = false,
                hasLoaded = true,
                hasLibraryData = raw.sessionCount > 0 || allPerDay.isNotEmpty(),
                messagesPerDay = userPerDay,
                totalSessions = raw.sessionCount,
                streakDays = calculateStreak(userPerDay, today),
                messagesThisWeek = allPerDay.countFrom(today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))),
                messagesThisMonth = allPerDay.countFrom(today.withDayOfMonth(1)),
                totalCharsReceived = io.ext.totalAssistantChars,
                modelCounts = modelUsages,
                assistantCounts = assistantUsages,
                hourlyDistribution = hourlyDistribution,
                topSessions = topSessionInfos,
                hasAnyUsage = io.hasAnyUsage,
            )
            StatsSnapshot(today, zone, allPerDay, assistantPerDay, baseline)
        }
    }

    private fun usageDao(): io.zer0.muse.data.stats.UsageRecordDao =
        org.koin.core.context.GlobalContext.get()
            .get<io.zer0.muse.data.session.MuseDb>()
            .usageRecordDao()

    private fun StatsSnapshot.forRange(range: StatsTimeRange, usage: StatsUsageSlice): StatsUiState {
        val start = when (range) {
            StatsTimeRange.ALL_TIME -> null
            StatsTimeRange.THIS_MONTH -> today.withDayOfMonth(1)
            StatsTimeRange.THIS_WEEK -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            StatsTimeRange.TODAY -> today
        }
        val total = allPerDay.countFrom(start)
        val firstDay = start ?: allPerDay.keys.minOrNull() ?: today
        val days = ChronoUnit.DAYS.between(firstDay, today) + 1
        val mostActive = baseline.messagesPerDay.asSequence()
            .filter { (date, _) -> start == null || date >= start }
            .maxByOrNull { it.value }
            ?.let { it.key to it.value }
        return baseline.copy(
            timeRange = range,
            totalMessages = total,
            totalAiMessages = assistantPerDay.countFrom(start),
            totalUserMessages = baseline.messagesPerDay.countFrom(start),
            avgMessagesPerDay = if (days > 0) total.toDouble() / days else 0.0,
            mostActiveDay = mostActive,
            weeklyTrend = (6L downTo 0L).map { offset ->
                val date = today.minusDays(offset)
                date to if (start == null || date >= start) allPerDay[date].orZero() else 0
            },
            // 用量汇总随所选范围走。
            usageRequests = usage.requests,
            usagePromptTokens = usage.promptTokens,
            usageCompletionTokens = usage.completionTokens,
            usageReasoningTokens = usage.reasoningTokens,
            usageCachedTokens = usage.cachedTokens,
            usageCacheWriteTokens = usage.cacheWriteTokens,
            avgFirstTokenMs = usage.avgFirstTokenMs,
            usageBySource = usage.bySource,
            usageTopModels = usage.topModels,
            usageByDay = usage.byDay,
            backgroundUsageDetails = usage.backgroundDetails,
        )
    }

    private fun Int?.orZero(): Int = this ?: 0

    private fun Map<LocalDate, Int>.countFrom(start: LocalDate?): Int =
        entries.sumOf { (date, count) -> if (start == null || date >= start) count else 0 }

    private fun dailyCounts(timestamps: List<Long>, zone: ZoneId, coroutineContext: CoroutineContext): Map<LocalDate, Int> = buildMap {
        timestamps.forEachIndexed { index, value ->
            if (index % 512 == 0) coroutineContext.ensureActive()
            val date = Instant.ofEpochMilli(value).atZone(zone).toLocalDate()
            put(date, get(date).orZero() + 1)
        }
    }

    /** 计算从今天往回数的连续活跃天数(今天有消息才计 1,否则直接 0)。 */
    private fun calculateStreak(perDay: Map<LocalDate, Int>, today: LocalDate): Int {
        var streak = 0
        var date = today
        while (perDay.containsKey(date)) {
            streak++
            date = date.minusDays(1)
        }
        return streak
    }
}
