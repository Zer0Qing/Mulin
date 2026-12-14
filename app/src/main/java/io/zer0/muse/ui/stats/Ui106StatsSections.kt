package io.zer0.muse.ui.stats

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.data.session.SessionUsageAggregate
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import org.koin.compose.koinInject
import java.text.NumberFormat
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun Ui106StatsSummary(
    state: StatsViewModel.StatsUiState,
    rangeLabel: String,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val locale = LocalConfiguration.current.locales[0]
    val integers = remember(locale) { NumberFormat.getIntegerInstance(locale) }
    val decimals = remember(locale) {
        NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 1 }
    }
    CardGroup {
        content(key = "summary") {
            Column(
                modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                Ui106StatsScope(stringResource(R.string.stats_scope_messages, rangeLabel))
                Text(
                    text = integers.format(state.totalMessages),
                    style = MaterialTheme.typography.displaySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                Ui106StatsDatum(
                    label = stringResource(R.string.stats_total_sessions),
                    value = integers.format(state.totalSessions),
                    supporting = stringResource(R.string.stats_scope_all_time),
                )
            }
        }
        navigationItem(
            key = "summary_details",
            title = stringResource(R.string.ui106_about_summary_details),
            expanded = expanded,
            titleMaxLines = Int.MAX_VALUE,
            onClick = onToggle,
        )
        if (expanded) {
            content(key = "additional_metrics") {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    Ui106StatsScope(rangeLabel)
                    Ui106StatsDatum(stringResource(R.string.stats_avg_daily), decimals.format(state.avgMessagesPerDay))
                    val busiestDay = state.mostActiveDay
                    if (busiestDay != null) {
                        val date = busiestDay.first.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
                        Ui106StatsDatum(
                            label = stringResource(R.string.stats_most_active_day),
                            value = integers.format(busiestDay.second),
                            supporting = date,
                        )
                    }
                    Ui106StatsScope(stringResource(R.string.stats_scope_all_time))
                    Ui106StatsDatum(
                        stringResource(R.string.ui106_about_active_days),
                        integers.format(state.messagesPerDay.size),
                    )
                    Ui106StatsDatum(stringResource(R.string.stats_streak), integers.format(state.streakDays))
                    Ui106StatsDatum(stringResource(R.string.stats_this_month), integers.format(state.messagesThisMonth))
                }
            }
        }
    }
}

@Composable
internal fun Ui106StatsTokenUsage(state: StatsViewModel.StatsUiState) {
    val usage = SettingsDashboardTokenUsage.fromRecords(
        recordedRequests = state.usageRequests,
        inputTokens = state.usagePromptTokens,
        outputTokens = state.usageCompletionTokens,
        savedReplyChars = state.totalCharsReceived,
    )
    val format = ui106StatsIntegerFormat()
    val unavailable = stringResource(R.string.ux89_settings_usage_unavailable)
    CardGroup(
        title = { Text(stringResource(R.string.ux89_settings_usage_title)) },
        footer = { Text(stringResource(R.string.ux89_settings_usage_sources)) },
    ) {
        content(key = "usage_amounts") {
            Column(
                modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                Ui106StatsScope(stringResource(R.string.stats_scope_all_time))
                Ui106StatsDatum(
                    label = stringResource(R.string.ux89_settings_usage_reported),
                    value = usage.reported?.let { format.format(it) } ?: unavailable,
                )
                Ui106StatsDatum(
                    label = stringResource(R.string.ux89_settings_usage_estimated_reply),
                    value = usage.estimatedReply?.let { format.format(it) } ?: unavailable,
                )
            }
        }
    }
}

@Composable
internal fun Ui106StatsSessionRanking(sessions: List<StatsViewModel.TopSessionInfo>, onSelect: (String) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val summaryLimit = 5
    val shown = if (expanded) sessions else sessions.take(summaryLimit)
    CardGroup(
        title = { Text(stringResource(R.string.ui106_about_top_sessions)) },
        footer = { Text(stringResource(R.string.stats_scope_all_time)) },
    ) {
        shown.forEach { session ->
            navigationItem(
                key = session.sessionId,
                title = session.title,
                subtitle = stringResource(R.string.ui106_about_session_messages, session.count),
                titleMaxLines = Int.MAX_VALUE,
                icon = MuseIcons.chat,
                onClick = { onSelect(session.sessionId) },
            )
        }
        if (sessions.size > summaryLimit) {
            navigationItem(
                key = "toggle_session_ranking",
                title = stringResource(if (expanded) R.string.stats_collapse else R.string.stats_view_all),
                titleMaxLines = Int.MAX_VALUE,
                expanded = expanded,
                onClick = { expanded = !expanded },
            )
        }
    }
}

private sealed interface Ui106SessionUsage {
    data object Loading : Ui106SessionUsage
    data object Unavailable : Ui106SessionUsage
    data object Failed : Ui106SessionUsage
    data class Loaded(val title: String, val usage: SessionUsageAggregate) : Ui106SessionUsage
}

@Composable
internal fun Ui106StatsSessionDetails(
    session: StatsViewModel.TopSessionInfo,
    onDismiss: () -> Unit,
    onOpenSession: () -> Unit,
) {
    val repository: SessionRepository = koinInject()
    var retry by remember(session.sessionId) { mutableIntStateOf(0) }
    val detail by produceState<Ui106SessionUsage>(Ui106SessionUsage.Loading, session.sessionId, retry) {
        value = Ui106SessionUsage.Loading
        resultOf {
            val current = repository.getSearchConversation(session.sessionId)
            if (current == null) {
                Ui106SessionUsage.Unavailable
            } else {
                Ui106SessionUsage.Loaded(current.title, repository.getUsageTotalsBySession(current.id))
            }
        }.onSuccess { value = it }
            .onError { _, cause ->
                Logger.w("StatsScreen", "Could not read usage for the selected conversation", cause)
                value = Ui106SessionUsage.Failed
            }
    }
    val current = detail
    val format = ui106StatsIntegerFormat()
    val untitled = stringResource(R.string.artifact_untitled)

    MuseBottomSheet(
        onDismissRequest = onDismiss,
        headerContent = {
            Text(
                text = stringResource(R.string.ui106_about_session_usage),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
        },
    ) {
        when (current) {
            Ui106SessionUsage.Loading -> Box(
                Modifier.fillMaxWidth().padding(MuseSpacing.lg),
                contentAlignment = Alignment.Center,
            ) { MuseSpinner() }
            Ui106SessionUsage.Unavailable -> Text(
                text = stringResource(R.string.ui106_about_session_unavailable),
                modifier = Modifier.padding(MusePaddings.cardInner),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Ui106SessionUsage.Failed -> MuseErrorStateBox(
                message = stringResource(R.string.common_load_failed),
                onRetry = { retry++ },
            )
            is Ui106SessionUsage.Loaded -> {
                Text(
                    text = current.title.ifBlank { untitled },
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(vertical = MuseSpacing.sm),
                )
                CardGroup {
                    content(key = "session_usage") {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                        ) {
                            Ui106StatsScope(stringResource(R.string.stats_scope_all_time))
                            Ui106StatsDatum(
                                label = stringResource(R.string.stats_total_messages),
                                value = format.format(session.count),
                            )
                            Ui106StatsScope(stringResource(R.string.ux89_settings_usage_reported))
                            if (current.usage.requests > 0) {
                                Ui106StatsDatum(
                                    label = stringResource(R.string.ui106_about_recorded_requests),
                                    value = format.format(current.usage.requests),
                                )
                                Ui106StatsDatum(
                                    label = stringResource(R.string.ui106_about_input_tokens),
                                    value = format.format(current.usage.promptTokens),
                                )
                                Ui106StatsDatum(
                                    label = stringResource(R.string.ui106_about_output_tokens),
                                    value = format.format(current.usage.completionTokens),
                                )
                            } else {
                                Text(stringResource(R.string.ux89_settings_usage_unavailable))
                            }
                        }
                    }
                }
                MuseCapsuleButton(
                    text = stringResource(R.string.command_palette_open_session),
                    onClick = onOpenSession,
                    modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget).testTag("ui106_about_open_session"),
                    fillWidth = false,
                    labelMaxLines = Int.MAX_VALUE,
                )
            }
        }
    }
}

@Composable
private fun Ui106StatsDatum(label: String, value: String, supporting: String? = null) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            if (supporting != null) Ui106StatsScope(supporting)
        }
        Text(
            text = value,
            modifier = Modifier.weight(0.7f),
            style = MaterialTheme.typography.titleSmall,
            textAlign = TextAlign.End,
        )
    }
}

@Composable
private fun Ui106StatsScope(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun ui106StatsIntegerFormat(): NumberFormat {
    val locale = LocalConfiguration.current.locales[0]
    return remember(locale) { NumberFormat.getIntegerInstance(locale) }
}
