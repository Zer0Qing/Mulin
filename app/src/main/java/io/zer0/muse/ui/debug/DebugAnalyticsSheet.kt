@file:Suppress("FunctionNaming", "LongMethod")

package io.zer0.muse.ui.debug

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.analytics.AnalyticsSnapshot
import io.zer0.muse.data.analytics.LocalAnalyticsTracker
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.safeFraction
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.bodySmallStrong
import org.koin.compose.koinInject

// ════════════════════════════════════════════════════════════════════════════
// P3-2:本地数据分析面板 — 把 LocalAnalyticsTracker 已采集但未 UI 化的指标透出
//
//  数据源:LocalAnalyticsTracker.getSnapshot() → AnalyticsSnapshot
//         LocalAnalyticsTracker.getFeatureUsage() → List<Pair<String, Int>>(已按 count 降序)
//  隐私:所有数据仅本地 DataStore,无任何上报
// ════════════════════════════════════════════════════════════════════════════

/**
 * 本地数据分析底部面板。
 *
 * 展示内容:
 *  - 核心指标卡片:DAU 今日 / MAU 本月 / 总会话 / 总消息 / 启动次数 / 崩溃次数(含崩溃率)
 *  - 留存卡片:D1 / D7 / D30 留存标记
 *  - 最近活跃日期
 *  - 功能使用 Top 10(按 count 降序,空时提示)
 */
@Composable
internal fun AnalyticsSheet(onDismiss: () -> Unit) {
    val tracker: LocalAnalyticsTracker = koinInject()
    val db: io.zer0.muse.data.session.MuseDb = koinInject()

    var snapshot by remember { mutableStateOf<AnalyticsSnapshot?>(null) }
    var featureUsage by remember { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var retry by remember { mutableStateOf(0) }

    LaunchedEffect(retry) {
        loading = true
        try {
            val counts = tracker.getSnapshot()
            val sessions = db.sessionDao().count()
            val messages = db.messageDao().countUserMessages()
            featureUsage = tracker.getFeatureUsage()
            snapshot = counts.copy(
                totalSessions = sessions,
                totalMessages = messages,
                firstChatCompleted = messages > 0,
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("DebugAnalyticsSheet", "Could not load local analytics", e)
            snapshot = null
        } finally {
            loading = false
        }
    }

    MuseSelectionSheet(
        title = stringResource(R.string.debug_analytics_title),
        onDismissRequest = onDismiss,
    ) {
        val current = snapshot
        when {
            loading -> Text(
                stringResource(R.string.debug_loading_analytics),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            current == null -> CardGroup {
                item(headlineContent = { Text(stringResource(R.string.debug_analytics_load_failed)) })
                item(onClick = { retry++ }, headlineContent = { Text(stringResource(R.string.common_retry)) })
            }
            else -> {
                val unavailable = stringResource(R.string.settings_fix_unavailable)
                val yes = stringResource(R.string.debug_value_yes)
                val no = stringResource(R.string.debug_value_no)
                val totals = listOf(
                    stringResource(R.string.debug_metric_total_sessions) to current.totalSessions.toString(),
                    stringResource(R.string.settings_fix_user_messages) to current.totalMessages.toString(),
                    stringResource(R.string.debug_metric_launch_count) to current.launchCount.toString(),
                    stringResource(R.string.debug_metric_crash_count) to unavailable,
                    stringResource(R.string.debug_metric_dau_today) to current.dauToday.toString(),
                    stringResource(R.string.debug_metric_mau_month) to current.mauMonth.toString(),
                )
                CardGroup {
                    totals.forEach { (label, value) -> content { StatusRow(label, value) } }
                }
                FeatureUsageSection(featureUsage)
                CardGroup(title = { Text(stringResource(R.string.debug_retention_title)) }) {
                    val retention = listOf(
                        R.string.debug_retention_d1 to current.d1Retention,
                        R.string.debug_retention_d7 to current.d7Retention,
                        R.string.debug_retention_d30 to current.d30Retention,
                    )
                    retention.forEach { (label, value) ->
                        content(key = label) { StatusRow(stringResource(label), if (value > 0) yes else no) }
                    }
                }
                CardGroup {
                    content {
                        StatusRow(stringResource(R.string.debug_status_first_chat), if (current.firstChatCompleted) yes else no)
                    }
                    content {
                        StatusRow(stringResource(R.string.debug_status_memory_adopted), if (current.memoryAdopted) yes else unavailable)
                    }
                    if (current.lastActiveDate.isNotBlank()) {
                        content {
                            StatusRow(stringResource(R.string.debug_status_last_active), current.lastActiveDate)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmallStrong,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(0.6f, fill = false),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun FeatureUsageSection(usage: List<Pair<String, Int>>) {
    CardGroup(title = { Text(stringResource(R.string.debug_feature_usage_top)) }) {
        if (usage.isEmpty()) {
            item(headlineContent = { Text(stringResource(R.string.settings_fix_unavailable)) })
        } else {
            val maxCount = usage.maxOf { it.second }.coerceAtLeast(1)
            usage.take(10).forEach { (name, count) ->
                content(key = name) {
                    FeatureUsageRow(name, count, (count.toFloat() / maxCount).safeFraction())
                }
            }
        }
    }
}

@Composable
private fun FeatureUsageRow(name: String, count: Int, fraction: Float) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            Text(
                text = name,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f, fill = false),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        // 简化条形图:用 Surface 高度表示比例
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(MuseSpacing.xs),
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(fraction),
                color = MaterialTheme.accentColors.accent,
                content = {},
            )
        }
    }
}

