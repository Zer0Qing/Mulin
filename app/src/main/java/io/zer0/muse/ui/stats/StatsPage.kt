package io.zer0.muse.ui.stats

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseActionSheetRow
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MusePropertyOptions
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.museAnimateItem
import io.zer0.muse.ui.common.navigation.MuseCompactTitleHeader
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseScaffold
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.titleMediumStrong
import org.koin.androidx.compose.koinViewModel
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.roundToInt
import io.zer0.muse.data.primaryLocale

@Composable
fun StatsScreen(onBack: () -> Unit, onOpenSession: (String) -> Unit = {}, viewModel: StatsViewModel = koinViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var selectedSessionId by rememberSaveable { mutableStateOf<String?>(null) }
    var activityExpanded by rememberSaveable { mutableStateOf(false) }
    var summaryExpanded by rememberSaveable { mutableStateOf(false) }

    MuseScaffold(
        topBar = {
            MuseCompactTitleHeader(
                title = stringResource(R.string.ui106_about_stats_title),
                onBack = onBack,
                titleMaxLines = Int.MAX_VALUE,
                actions = {
                    MuseTactileButton(
                        icon = MuseIcons.share,
                        enabled = state.hasLoaded && !state.isLoading && !state.loadFailed,
                        onClick = { shareStatsSummary(context, state) },
                        contentDescription = stringResource(R.string.stats_export_cd),
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                },
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        when {
            !state.hasLoaded && state.isLoading -> Box(
                Modifier.fillMaxSize().padding(innerPadding),
                contentAlignment = Alignment.Center,
            ) { MuseSpinner() }
            !state.hasLoaded && state.loadFailed -> Box(
                Modifier.fillMaxSize().padding(innerPadding).padding(horizontal = MusePaddings.screen),
                contentAlignment = Alignment.Center,
            ) {
                MuseErrorStateBox(stringResource(R.string.common_load_failed), onRetry = viewModel::loadStats)
            }
            state.hasLoaded && !state.hasLibraryData && !state.hasAnyUsage -> EmptyStatsState(
                modifier = Modifier.fillMaxSize().padding(innerPadding),
            )
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = MusePaddings.screen,
                    end = MusePaddings.screen,
                    top = innerPadding.calculateTopPadding() + MuseSpacing.sm,
                    bottom = innerPadding.calculateBottomPadding() + MuseSpacing.lg,
                ),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.sectionGap),
            ) {
                item(key = "time_range_filter") {
                    val ranges = StatsTimeRange.entries
                    MusePropertyOptions(
                        title = stringResource(R.string.stats_range_cd),
                        options = ranges.map { stringResource(it.labelRes) },
                        selectedIndex = if (state.isLoading) (state.requestedRange ?: state.timeRange).ordinal else state.timeRange.ordinal,
                        onSelect = { viewModel.setTimeRange(ranges[it]) },
                        modifier = Modifier.testTag("ui106_about_stats_range"),
                    )
                }
                item(key = "metrics_grid") {
                    when {
                        state.isLoading -> Box(Modifier.fillMaxWidth().padding(MuseSpacing.lg), contentAlignment = Alignment.Center) {
                            MuseSpinner()
                        }
                        state.loadFailed -> MuseErrorStateBox(
                            message = stringResource((state.requestedRange ?: state.timeRange).labelRes) +
                                " · " + stringResource(R.string.common_load_failed),
                            onRetry = viewModel::loadStats,
                        )
                        else -> Ui106StatsSummary(
                            state = state,
                            rangeLabel = stringResource(state.timeRange.labelRes),
                            expanded = summaryExpanded,
                            onToggle = { summaryExpanded = !summaryExpanded },
                        )
                    }
                }
                item(key = "trend") { TrendCard(state.messagesPerDay) }
                if (state.topSessions.isNotEmpty()) {
                    item(key = "top_sessions") {
                        Ui106StatsSessionRanking(state.topSessions, onSelect = { selectedSessionId = it })
                    }
                }
                item(key = "token_usage") { Ui106StatsTokenUsage(state, stringResource(state.timeRange.labelRes)) }
                item(key = "stats_scope") {
                    Text(
                        text = stringResource(R.string.stats_device_scope),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                item(key = "activity_details") {
                    CardGroup {
                        navigationItem(
                            key = "expand_activity",
                            title = stringResource(R.string.ui106_about_activity_details),
                            icon = MuseIcons.chartBar,
                            expanded = activityExpanded,
                            titleMaxLines = Int.MAX_VALUE,
                            onClick = { activityExpanded = !activityExpanded },
                        )
                    }
                }
                if (activityExpanded) {
                    item(key = "heatmap") { HeatmapCard(state.messagesPerDay, modifier = museAnimateItem()) }
                    item(key = "hourly") { HourlyDistributionCard(state.hourlyDistribution, modifier = museAnimateItem()) }
                    item(key = "assistant_donut") { AssistantDonutCard(state.assistantCounts, modifier = museAnimateItem()) }
                    item(key = "top_models") { TopModelsCard(state.modelCounts, modifier = museAnimateItem()) }
                }
            }
        }
    }

    selectedSessionId?.let { id ->
        val session = state.topSessions.firstOrNull { it.sessionId == id }
        if (session != null) {
            Ui106StatsSessionDetails(
                session = session,
                onDismiss = { selectedSessionId = null },
                onOpenSession = {
                    selectedSessionId = null
                    onOpenSession(id)
                },
            )
        }
    }
}

@Composable
private fun EmptyStatsState(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()).padding(MusePaddings.largeGap),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        Spacer(Modifier.height(MusePaddings.emptyStateGap))
        Icon(
            imageVector = MuseIcons.messages,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(MuseIconSizes.iconEmpty),
        )
        Text(
            text = stringResource(R.string.stats_empty_title),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

private val StatsTimeRange.labelRes: Int
    get() = when (this) {
        StatsTimeRange.ALL_TIME -> R.string.stats_scope_all_time
        StatsTimeRange.THIS_MONTH -> R.string.stats_range_month
        StatsTimeRange.THIS_WEEK -> R.string.stats_range_week
        StatsTimeRange.TODAY -> R.string.stats_range_today
    }

// ── 5. 热力图卡片(单 Canvas) ─────────────────────────────────────────

/**
 * 热力图卡片:标题 + Canvas 网格 + 图例。
 *
 * - 单 Canvas + drawRoundRect 绘制 53 周 × 7 天(替代 371 个 Box)
 * - 配色:5 级灰阶(透明度 0/0.2/0.4/0.7/1.0)用 onSurface,不用 primary
 * - 点击单元格显示当天消息数 tooltip
 */
@Composable
private fun HeatmapCard(messagesPerDay: Map<LocalDate, Int>, modifier: Modifier = Modifier) {
    var selectedDay by rememberSaveable { mutableStateOf<Long?>(null) }
    var showDailyDetails by rememberSaveable { mutableStateOf(false) }
    val today = LocalDate.now()
    val firstDate = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY)).minusWeeks(52)
    val locale = LocalConfiguration.current.primaryLocale()
    val dateFormatter = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
    val detailsTitle = stringResource(R.string.stats_daily_details)

    MuseSurface(
        modifier = modifier.fillMaxWidth(),
        shape = MuseShapes.extraLarge,
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.screen),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            Text(
                text = stringResource(R.string.stats_heatmap),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            // Tooltip 行:显示选中日期的消息数,或提示
            Text(
                text = selectedDay?.let { day ->
                    val date = LocalDate.ofEpochDay(day)
                    stringResource(R.string.stats_tooltip_messages, date.format(dateFormatter), messagesPerDay[date] ?: 0)
                } ?: stringResource(R.string.stats_tooltip_hint),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            MuseCapsuleButton(
                text = detailsTitle,
                onClick = { showDailyDetails = true },
                fillWidth = false,
                variant = IosCapsuleButtonVariant.Secondary,
            )
            CanvasHeatmap(
                messagesPerDay = messagesPerDay,
                today = today,
                startSunday = firstDate,
                onCellTap = { selectedDay = it.toEpochDay() },
            )
            // 图例:少 ↔ 多
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.stats_less),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(2.dp))
                val onSurface = MaterialTheme.colorScheme.onSurface
                val surfaceVariant = MaterialTheme.colorScheme.surfaceVariant
                val heatmapLegendCd = stringResource(R.string.stats_heatmap_legend_cd)
                Canvas(
                    modifier = Modifier
                        .width(70.dp)
                        .height(10.dp)
                        .semantics { contentDescription = heatmapLegendCd },
                ) {
                    val cellSize = 10.dp.toPx()
                    val spacing = 2.dp.toPx()
                    val steps = listOf(0f, 0.2f, 0.4f, 0.7f, 1f)
                    steps.forEachIndexed { idx, alpha ->
                        val color = if (alpha == 0f) surfaceVariant else onSurface.copy(alpha = alpha)
                        drawRoundRect(
                            color = color,
                            topLeft = Offset(x = idx * (cellSize + spacing), y = 0f),
                            size = Size(cellSize, cellSize),
                            cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                        )
                    }
                }
                Spacer(Modifier.width(2.dp))
                Text(
                    text = stringResource(R.string.stats_more),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    if (showDailyDetails) {
        Ui106StatsDailyDetails(
            firstDate = firstDate,
            lastDate = today,
            messagesPerDay = messagesPerDay,
            onDismiss = { showDailyDetails = false },
            onSelect = {
                selectedDay = it.toEpochDay()
                showDailyDetails = false
            },
        )
    }
}

@Composable
private fun Ui106StatsDailyDetails(
    firstDate: LocalDate,
    lastDate: LocalDate,
    messagesPerDay: Map<LocalDate, Int>,
    onDismiss: () -> Unit,
    onSelect: (LocalDate) -> Unit,
) {
    val locale = LocalConfiguration.current.primaryLocale()
    val dateFormatter = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
    val days = remember(firstDate, lastDate) { lastDate.toEpochDay() downTo firstDate.toEpochDay() }
    MuseBottomSheet(
        onDismissRequest = onDismiss,
        scrollContent = false,
        headerContent = { Text(stringResource(R.string.stats_daily_details), style = MaterialTheme.typography.titleMedium) },
    ) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
            items(count = days.count(), key = { days.first - it }) { index ->
                val date = LocalDate.ofEpochDay(days.first - index)
                MuseActionSheetRow(
                    text = stringResource(
                        R.string.stats_tooltip_messages,
                        date.format(dateFormatter),
                        messagesPerDay[date] ?: 0,
                    ),
                    modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                    maxLines = Int.MAX_VALUE,
                    onClick = { onSelect(date) },
                )
            }
        }
    }
}

/**
 * Canvas 热力图:53 周 × 7 天,单节点绘制。
 *
 * - 左侧固定列:周几标签(Mon/Wed/Fri)
 * - 右侧滚动区:月份标签行 + Canvas 网格
 * - 点击命中:根据 offset 计算 weekIdx/dow,反推日期
 * - 配色:5 级灰阶(0/0.2/0.4/0.7/1.0),用 onSurface,不用 primary
 */
@Composable
private fun CanvasHeatmap(messagesPerDay: Map<LocalDate, Int>, today: LocalDate, startSunday: LocalDate, onCellTap: (LocalDate) -> Unit) {
    val numWeeks = 53
    // 四分位数(只在有消息的日子中算)
    val activeCounts = messagesPerDay.values.filter { it > 0 }.sorted()
    val q1 = activeCounts.getOrElse((activeCounts.size * 0.25).toInt()) { 1 }
    val q2 = activeCounts.getOrElse((activeCounts.size * 0.50).toInt()) { 2 }
    val q3 = activeCounts.getOrElse((activeCounts.size * 0.75).toInt()) { 3 }

    val cellSize = 11.dp
    val cellSpacing = 2.dp
    val monthLabelHeight = 14.dp

    val density = LocalDensity.current
    val cellPx = with(density) { cellSize.toPx() }
    val spacingPx = with(density) { cellSpacing.toPx() }
    val stepPx = cellPx + spacingPx
    val cornerPx = with(density) { 2.dp.toPx() }
    val gridWidthDp = (numWeeks * (cellSize.value + cellSpacing.value) - cellSpacing.value).dp
    val gridHeightDp = (7 * (cellSize.value + cellSpacing.value) - cellSpacing.value).dp

    // 周几标签:只显示 Mon/Wed/Fri 节省空间(Sun=0 索引)
    val locale = LocalConfiguration.current.primaryLocale()
    val dowLabels = List(7) { offset ->
        if (offset == 1 || offset == 3 || offset == 5) {
            startSunday.plusDays(offset.toLong()).dayOfWeek.getDisplayName(TextStyle.NARROW, locale)
        } else {
            ""
        }
    }

    val onSurface = MaterialTheme.colorScheme.onSurface
    val surfaceVariant = MaterialTheme.colorScheme.surfaceVariant
    val outline = MaterialTheme.colorScheme.outline

    // 初始滚到最右(最新一周)
    val scrollState = rememberScrollState(initial = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 0 else Int.MAX_VALUE)

    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        // 左侧固定列:顶部留白 + 7 个周几标签
        Column(
            modifier = Modifier.width(16.dp),
            verticalArrangement = Arrangement.spacedBy(cellSpacing),
        ) {
            Spacer(Modifier.height(monthLabelHeight + 2.dp))
            dowLabels.forEach { label ->
                Box(
                    modifier = Modifier.size(cellSize),
                    contentAlignment = Alignment.Center,
                ) {
                    if (label.isNotEmpty()) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = MaterialTheme.typography.labelSmall.fontSize * 0.7,
                            color = outline,
                        )
                    }
                }
            }
        }

        // 右侧滚动区:月份标签行 + Canvas 网格
        Column(
            modifier = Modifier.horizontalScroll(scrollState),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            // 月份标签行:遍历 53 周,每周取该周内第一个 dayOfMonth==1 的日期
            TimeAxis(horizontalArrangement = Arrangement.spacedBy(cellSpacing)) {
                for (weekIdx in 0 until numWeeks) {
                    val weekStart = startSunday.plusDays((weekIdx * 7).toLong())
                    val labelDate = (0..6)
                        .map { weekStart.plusDays(it.toLong()) }
                        .firstOrNull { it.dayOfMonth == 1 }
                    Box(
                        modifier = Modifier
                            .width(cellSize)
                            .height(monthLabelHeight),
                        contentAlignment = Alignment.BottomStart,
                    ) {
                        if (labelDate != null) {
                            Text(
                                text = if (labelDate.monthValue == 1) {
                                    labelDate.year.toString()
                                } else {
                                    labelDate.month.getDisplayName(TextStyle.SHORT, locale)
                                },
                                modifier = Modifier.wrapContentWidth(unbounded = true),
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = MaterialTheme.typography.labelSmall.fontSize * 0.75,
                                color = outline,
                                softWrap = false,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            val heatmapCd = stringResource(R.string.stats_heatmap_cd, numWeeks)
            // Canvas 热力图主体:53 列(周)× 7 行(天),单节点
            Canvas(
                modifier = Modifier
                    .width(gridWidthDp)
                    .height(gridHeightDp)
                    .semantics { contentDescription = heatmapCd }
                    .pointerInput(today, startSunday) {
                        detectTapGestures { offset ->
                            val weekIdx = (offset.x / stepPx).toInt()
                            val dow = (offset.y / stepPx).toInt()
                            if (weekIdx in 0 until numWeeks && dow in 0..6) {
                                val date = startSunday.plusDays((weekIdx * 7 + dow).toLong())
                                if (!date.isAfter(today)) {
                                    onCellTap(date)
                                }
                            }
                        }
                    },
            ) {
                for (weekIdx in 0 until numWeeks) {
                    for (dow in 0..6) {
                        val date = startSunday.plusDays((weekIdx * 7 + dow).toLong())
                        val isFuture = date.isAfter(today)
                        val count = if (isFuture) 0 else (messagesPerDay[date] ?: 0)
                        val alpha = when {
                            isFuture -> -1f
                            count == 0 -> 0f
                            count <= q1 -> 0.2f
                            count <= q2 -> 0.4f
                            count <= q3 -> 0.7f
                            else -> 1f
                        }
                        val color = when {
                            alpha < 0f -> surfaceVariant.copy(alpha = 0.3f)
                            alpha == 0f -> surfaceVariant
                            else -> onSurface.copy(alpha = alpha)
                        }
                        val x = weekIdx * stepPx
                        val y = dow * stepPx
                        drawRoundRect(
                            color = color,
                            topLeft = Offset(x, y),
                            size = Size(cellPx, cellPx),
                            cornerRadius = CornerRadius(cornerPx, cornerPx),
                        )
                    }
                }
            }
        }
    }
}

// ── 6. 趋势卡片(7/30/90 天 + 平均线) ────────────────────────────────

/**
 * 趋势卡片:时间窗口切换(7/30/90 天)+ 折线图 + 平均线(虚线)+ 末端高亮。
 *
 * - 数据源:messagesPerDay(全量历史,本地按窗口截取)
 * - Canvas 绘制折线 + 末端圆点(primary)+ 平均线(outline 虚线)
 * - 横轴:7 天显示周几,30/90 天显示 M/d
 */
@Composable
private fun TrendCard(messagesPerDay: Map<LocalDate, Int>, modifier: Modifier = Modifier) {
    val locale = LocalConfiguration.current.primaryLocale()
    var windowDays by rememberSaveable { mutableStateOf(7) }
    var selectedDay by rememberSaveable { mutableStateOf<Long?>(null) }
    var showDailyDetails by rememberSaveable { mutableStateOf(false) }
    val today = LocalDate.now()

    // 按窗口截取趋势数据(oldest → today)
    val trendData = remember(messagesPerDay, windowDays, today) {
        (0 until windowDays).map { offset ->
            val date = today.minusDays((windowDays - 1 - offset).toLong())
            date to (messagesPerDay[date] ?: 0)
        }
    }
    val counts = trendData.map { it.second }
    val selectedIndex = trendData.indexOfFirst { it.first.toEpochDay() == selectedDay }
        .takeIf { it >= 0 } ?: trendData.lastIndex
    val maxCount = counts.maxOrNull()?.takeIf { it > 0 } ?: 0
    val avg = if (counts.isNotEmpty()) counts.average() else 0.0
    val hasData = counts.any { it > 0 }

    val onSurface = MaterialTheme.colorScheme.onSurface
    val outline = MaterialTheme.colorScheme.outline
    val primary = MaterialTheme.colorScheme.primary
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant

    val windows = listOf(7, 30, 90)
    val windowLabels = listOf(
        stringResource(R.string.stats_trend_window_7d),
        stringResource(R.string.stats_trend_window_30d),
        stringResource(R.string.stats_trend_window_90d),
    )

    MuseSurface(
        modifier = modifier.fillMaxWidth(),
        shape = MuseShapes.extraLarge,
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.screen),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            Text(
                text = stringResource(R.string.ui106_about_user_message_trend),
                style = MaterialTheme.typography.titleMedium,
                color = onSurface,
            )
            MusePropertyOptions(
                title = stringResource(R.string.stats_range_cd),
                options = windowLabels,
                selectedIndex = windows.indexOf(windowDays),
                onSelect = { windowDays = windows[it] },
            )

            if (!hasData) {
                EmptyStatsHint()
            } else {
                // 折线图
                val trendChartCd = stringResource(R.string.stats_trend_chart_cd)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(100.dp),
                ) {
                    Canvas(
                        modifier = Modifier.fillMaxSize()
                            .pointerInput(trendData) {
                                detectTapGestures { position ->
                                    val inset = MuseSpacing.xs.toPx()
                                    val plotWidth = (size.width - 2 * inset).coerceAtLeast(1f)
                                    val index = ((position.x - inset) / plotWidth * trendData.lastIndex)
                                        .roundToInt().coerceIn(0, trendData.lastIndex)
                                    selectedDay = trendData[index].first.toEpochDay()
                                }
                            }
                            .semantics { contentDescription = trendChartCd },
                    ) {
                        val w = size.width
                        val h = size.height
                        val inset = MuseSpacing.xs.toPx()
                        val stepX = (w - 2 * inset).coerceAtLeast(1f) / counts.lastIndex
                        val padding = MuseSpacing.smTight.toPx()
                        val usableH = h - padding * 2

                        // 平均线(虚线)
                        val avgRatio = (avg.toFloat() / maxCount).coerceIn(0f, 1f)
                        val avgY = padding + (1f - avgRatio) * usableH
                        val dashEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)
                        drawLine(
                            color = outline,
                            start = Offset(0f, avgY),
                            end = Offset(w, avgY),
                            strokeWidth = 1.dp.toPx(),
                            pathEffect = dashEffect,
                        )

                        // 折线路径
                        val path = Path()
                        counts.forEachIndexed { idx, count ->
                            val x = inset + idx * stepX
                            val ratio = count.toFloat() / maxCount
                            val y = padding + (1f - ratio) * usableH
                            if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                        }
                        drawPath(
                            path = path,
                            color = onSurface,
                            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
                        )

                        val selectedX = inset + selectedIndex * stepX
                        val selectedRatio = counts[selectedIndex].toFloat() / maxCount
                        val selectedY = padding + (1f - selectedRatio) * usableH
                        drawCircle(
                            color = primary,
                            radius = inset,
                            center = Offset(selectedX, selectedY),
                        )
                    }
                }
                Text(
                    text = stringResource(
                        R.string.stats_tooltip_messages,
                        trendData[selectedIndex].first.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)),
                        counts[selectedIndex],
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = onSurface,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                // 平均值标签
                Text(
                    text = stringResource(R.string.stats_avg_label, avg),
                    style = MaterialTheme.typography.labelSmall,
                    color = onSurfaceVariant,
                )
                // 横轴标签
                TimeAxis(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    val labelPositions = if (windowDays == 7) {
                        (0 until windowDays).toList()
                    } else {
                        listOf(0, windowDays / 3, windowDays * 2 / 3, windowDays - 1)
                    }
                    labelPositions.forEach { pos ->
                        val (date, _) = trendData[pos]
                        val label = if (windowDays == 7) {
                            date.dayOfWeek.getDisplayName(TextStyle.NARROW, locale)
                        } else {
                            "${date.monthValue}/${date.dayOfMonth}"
                        }
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (pos == windowDays - 1) onSurface else outline,
                            modifier = Modifier.weight(1f),
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                MuseActionSheetRow(
                    text = stringResource(R.string.stats_daily_details),
                    modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                    icon = MuseIcons.calendarStats,
                    onClick = { showDailyDetails = true },
                )
            }
        }
    }
    if (showDailyDetails) {
        Ui106StatsDailyDetails(
            firstDate = trendData.first().first,
            lastDate = today,
            messagesPerDay = messagesPerDay,
            onDismiss = { showDailyDetails = false },
            onSelect = {
                selectedDay = it.toEpochDay()
                showDailyDetails = false
            },
        )
    }
}

// ── 7. 小时分布卡片(24 根柱状图) ────────────────────────────────────

/**
 * 小时活跃分布卡片:Canvas 24 根柱状图,峰值用 primary,其余用 onSurfaceVariant。
 */
@Composable
internal fun HourlyDistributionCard(hourlyDistribution: List<Int>, modifier: Modifier = Modifier) {
    val hours = if (hourlyDistribution.size == 24) {
        hourlyDistribution
    } else {
        IntArray(24) { idx ->
            hourlyDistribution.getOrElse(idx) { 0 }
        }.toList()
    }
    val maxCount = hours.maxOrNull()?.takeIf { it > 0 } ?: 0
    val peakHour = hours.indexOfFirst { it == maxCount && maxCount > 0 }
    val hasData = maxCount > 0

    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant
    val primary = MaterialTheme.colorScheme.primary
    val outline = MaterialTheme.colorScheme.outline
    val onSurface = MaterialTheme.colorScheme.onSurface

    MuseSurface(
        modifier = modifier.fillMaxWidth(),
        shape = MuseShapes.extraLarge,
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.screen),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            Text(
                text = stringResource(R.string.stats_hourly_dist),
                style = MaterialTheme.typography.titleMedium,
                color = onSurface,
            )

            if (!hasData) {
                EmptyStatsHint()
            } else {
                val resources = LocalResources.current
                val hourlyChartCd = stringResource(R.string.stats_hourly_chart_cd) + "\n" +
                    hours.mapIndexed { hour, count ->
                        resources.getString(R.string.stats_tooltip_messages, "$hour:00", count)
                    }.joinToString("\n")
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(100.dp),
                ) {
                    Canvas(modifier = Modifier.fillMaxSize().semantics { contentDescription = hourlyChartCd }) {
                        val w = size.width
                        val h = size.height
                        val barSpacing = 2.dp.toPx()
                        val totalSpacing = barSpacing * 23
                        val barWidth = (w - totalSpacing) / 24
                        val padding = 4.dp.toPx()
                        val usableH = h - padding

                        hours.forEachIndexed { idx, count ->
                            val ratio = if (maxCount > 0) count.toFloat() / maxCount else 0f
                            val barHeight = ratio * usableH
                            val x = idx * (barWidth + barSpacing)
                            val y = h - barHeight
                            val color = if (idx == peakHour) primary else onSurfaceVariant.copy(alpha = 0.6f)
                            drawRoundRect(
                                color = color,
                                topLeft = Offset(x, y),
                                size = Size(barWidth, barHeight.coerceAtLeast(2.dp.toPx())),
                                cornerRadius = CornerRadius(1.dp.toPx(), 1.dp.toPx()),
                            )
                        }
                    }
                }
                // 横轴:0, 6, 12, 18, 23
                TimeAxis(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    listOf(0, 6, 12, 18, 23).forEach { hour ->
                        Text(
                            text = "${hour}h",
                            style = MaterialTheme.typography.labelSmall,
                            color = outline,
                        )
                    }
                }
            }
        }
    }
}

// ── 8. 助手使用占比卡片(环形图) ──────────────────────────────────────

/**
 * 助手使用占比卡片:Canvas 环形图(donut),灰阶色系。
 *
 * - 环形分段:按数量降序,前 5 段用不同灰阶,其余归入"其他"
 * - 中心显示总消息数
 * - 下方图例:助手名 + 数量
 */
@Composable
private fun AssistantDonutCard(assistantCounts: List<StatsViewModel.AssistantUsage>, modifier: Modifier = Modifier) {
    val onSurface = MaterialTheme.colorScheme.onSurface
    val outline = MaterialTheme.colorScheme.outline
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant
    val surfaceVariant = MaterialTheme.colorScheme.surfaceVariant

    // 灰阶色系(从深到浅)
    val grayScale = listOf(
        onSurface,
        onSurface.copy(alpha = 0.7f),
        onSurface.copy(alpha = 0.5f),
        onSurface.copy(alpha = 0.35f),
        onSurface.copy(alpha = 0.2f),
    )

    // 按数量降序,取前 5,其余归入"其他"
    val sortedCounts = assistantCounts.sortedByDescending { it.count }
    val totalCount = sortedCounts.sumOf { it.count }
    val displayed = sortedCounts.take(5)
    val otherCount = sortedCounts.drop(5).sumOf { it.count }
    val segments = displayed.mapIndexed { idx, usage ->
        Triple(usage.assistantName, usage.count, grayScale.getOrElse(idx) { grayScale.last() })
    }.toMutableList()
    val otherLabel = stringResource(R.string.stats_other)
    if (otherCount > 0) {
        segments.add(Triple(otherLabel, otherCount, grayScale.last().copy(alpha = 0.1f)))
    }

    MuseSurface(
        modifier = modifier.fillMaxWidth(),
        shape = MuseShapes.extraLarge,
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.screen),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            Text(
                text = stringResource(R.string.stats_assistant_usage),
                style = MaterialTheme.typography.titleMedium,
                color = onSurface,
            )

            if (totalCount == 0) {
                EmptyStatsHint()
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.lg),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // 环形图
                    Box(
                        modifier = Modifier.size(120.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val w = size.width
                            val h = size.height
                            val cx = w / 2
                            val cy = h / 2
                            val radius = minOf(w, h) / 2 - 4.dp.toPx()
                            val strokeWidth = 16.dp.toPx()
                            val topLeft = Offset(cx - radius, cy - radius)
                            val arcSize = Size(radius * 2, radius * 2)

                            // 背景环(surfaceVariant)
                            drawArc(
                                color = surfaceVariant,
                                startAngle = 0f,
                                sweepAngle = 360f,
                                useCenter = false,
                                topLeft = topLeft,
                                size = arcSize,
                                style = Stroke(width = strokeWidth),
                            )

                            // 分段
                            var startAngle = -90f // 从顶部开始
                            segments.forEach { (_, count, color) ->
                                val sweep = if (totalCount > 0) 360f * count / totalCount else 0f
                                if (sweep > 0f) {
                                    drawArc(
                                        color = color,
                                        startAngle = startAngle,
                                        sweepAngle = sweep,
                                        useCenter = false,
                                        topLeft = topLeft,
                                        size = arcSize,
                                        style = Stroke(width = strokeWidth, cap = StrokeCap.Butt),
                                    )
                                    startAngle += sweep
                                }
                            }
                        }
                        // 中心:总消息数
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                text = formatCount(totalCount),
                                style = MaterialTheme.typography.titleMediumStrong,
                                color = onSurface,
                            )
                            Text(
                                text = stringResource(R.string.stats_total_messages),
                                style = MaterialTheme.typography.labelSmall,
                                color = onSurfaceVariant,
                            )
                        }
                    }

                    // 图例
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        segments.forEach { (name, count, color) ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(MaterialTheme.shapes.extraSmall)
                                        .background(color),
                                )
                                Text(
                                    text = name,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = onSurface,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = formatCount(count),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = outline,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// ── 9. Top 模型卡片(Top 5 + 展开) ───────────────────────────────────

/**
 * Top 模型卡片:默认显示 Top 5,"查看全部"展开后显示全部。
 *
 * - 每行:排名 + 模型名 + 数量 + 百分比 + 进度条(灰阶)
 * - 进度条用 onSurface(深)填充 + surfaceVariant 轨道,Top 1 用 primary 高亮
 */
@Composable
private fun TopModelsCard(modelCounts: List<StatsViewModel.ModelUsage>, modifier: Modifier = Modifier) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val onSurface = MaterialTheme.colorScheme.onSurface
    val outline = MaterialTheme.colorScheme.outline
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant
    val surfaceVariant = MaterialTheme.colorScheme.surfaceVariant
    val primary = MaterialTheme.colorScheme.primary

    MuseSurface(
        modifier = modifier.fillMaxWidth(),
        shape = MuseShapes.extraLarge,
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.screen),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            Text(
                text = stringResource(R.string.stats_top_functions),
                style = MaterialTheme.typography.titleMedium,
                color = onSurface,
            )
            if (modelCounts.size > 5) {
                MuseActionSheetRow(
                    text = stringResource(if (expanded) R.string.stats_collapse else R.string.stats_view_all),
                    icon = if (expanded) MuseIcons.chevronUp else MuseIcons.chevronDown,
                    modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                    onClick = { expanded = !expanded },
                )
            }

            val displayed = if (expanded) modelCounts else modelCounts.take(5)
            if (displayed.isEmpty()) {
                EmptyStatsHint()
            } else {
                val maxCount = (displayed.maxOfOrNull { it.count } ?: 0).coerceAtLeast(1)
                displayed.forEachIndexed { idx, usage ->
                    val ratio = usage.count.toFloat() / maxCount
                    val isTop = idx == 0
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // 排名 + 模型名
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                // LAYOUT-01: 排名徽章是纯装饰短文本(剩余宽度归右侧模型名的 weight),限 1 行。
                                Text(
                                    text = "#${idx + 1}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (isTop) onSurface else outline,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                )
                                Text(
                                    text = usage.modelName,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            // 数量 · 百分比
                            Text(
                                text = "${formatCount(usage.count)} · ${(usage.percentage * 100).toInt()}%",
                                style = MaterialTheme.typography.labelSmall,
                                color = outline,
                            )
                        }
                        // 进度条:轨道 + 填充(灰阶,Top 1 用 primary)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(MaterialTheme.shapes.extraSmall)
                                .background(surfaceVariant),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(ratio)
                                    .fillMaxHeight()
                                    .clip(MaterialTheme.shapes.extraSmall)
                                    .background(if (isTop) primary else onSurface.copy(alpha = 0.5f)),
                            )
                        }
                    }
                }
            }
        }
    }
}

// ── 辅助函数 ──────────────────────────────────────────────────────────

/** 空数据提示文本。 */
@Composable
private fun EmptyStatsHint() {
    Text(
        text = stringResource(R.string.stats_no_data),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * 大数格式化:>= 1M 用 "M" 后缀,>= 1K 用 "K" 后缀(保留 1 位小数,整数则省略小数)。
 */
private fun formatCount(count: Int): String = when {
    count >= 1_000_000 -> formatWithSuffix(count / 1_000_000.0, "M")
    count >= 1_000 -> formatWithSuffix(count / 1_000.0, "K")
    else -> count.toString()
}

/** 带后缀格式化:四舍五入到 1 位小数,整数部分省略小数点。 */
private fun formatWithSuffix(value: Double, suffix: String): String {
    val rounded = (value * 10).toLong() / 10.0
    return if (rounded == rounded.toLong().toDouble()) {
        "${rounded.toLong()}$suffix"
    } else {
        String.format(Locale.US, "%.1f", rounded) + suffix
    }
}

/**
 * 构建统计摘要文本(用于导出分享)。
 */
private fun buildStatsSummaryText(context: Context, state: StatsViewModel.StatsUiState): String = buildString {
    appendLine(context.getString(R.string.stats_summary_header))
    appendLine()
    appendLine(context.getString(state.timeRange.labelRes))
    appendLine(context.getString(R.string.stats_summary_total_messages, state.totalMessages))
    appendLine(context.getString(R.string.stats_summary_ai_replies, state.totalAiMessages))
    appendLine(context.getString(R.string.stats_summary_user_messages, state.totalUserMessages))
    appendLine(context.getString(R.string.stats_summary_avg_daily, String.format(Locale.US, "%.1f", state.avgMessagesPerDay)))
    state.mostActiveDay?.let { (date, count) ->
        appendLine(context.getString(R.string.stats_summary_most_active_day, date, count))
    }
    appendLine()
    appendLine(context.getString(R.string.stats_summary_week_messages, state.messagesThisWeek))
    appendLine(context.getString(R.string.stats_summary_month_messages, state.messagesThisMonth))
    appendLine()
    appendLine(context.getString(R.string.stats_scope_all_time))
    appendLine(context.getString(R.string.stats_summary_total_sessions, state.totalSessions))
    appendLine(context.getString(R.string.stats_summary_streak_days, state.streakDays))
    appendLine()
    if (state.modelCounts.isNotEmpty()) {
        appendLine(context.getString(R.string.stats_summary_models_header))
        state.modelCounts.take(10).forEachIndexed { i, m ->
            appendLine(
                context.getString(R.string.stats_summary_model_line, i + 1, m.modelName, m.count, (m.percentage * 100).toInt().toString()),
            )
        }
    }
    appendLine()
    if (state.assistantCounts.isNotEmpty()) {
        appendLine(context.getString(R.string.stats_summary_assistants_header))
        state.assistantCounts.forEach { a ->
            appendLine(context.getString(R.string.stats_summary_assistant_line, a.assistantName, a.count))
        }
    }
}

/**
 * 调起系统分享,导出统计摘要文本。
 */
private fun shareStatsSummary(context: Context, state: StatsViewModel.StatsUiState) {
    val summary = buildStatsSummaryText(context, state)
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.stats_export_subject))
        putExtra(Intent.EXTRA_TEXT, context.getString(R.string.stats_device_scope) + "\n\n" + summary)
    }
    io.zer0.muse.util.ShareIntentHelper.startChooserSafely(context, sendIntent, context.getString(R.string.stats_export_chooser))
}

// 时间轴与画布共用从左向右递增的物理坐标，卡片中的操作和标题仍随系统方向排列。
@Composable
private fun TimeAxis(
    modifier: Modifier = Modifier,
    horizontalArrangement: Arrangement.Horizontal,
    content: @Composable RowScope.() -> Unit,
) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(modifier = modifier, horizontalArrangement = horizontalArrangement, content = content)
    }
}
