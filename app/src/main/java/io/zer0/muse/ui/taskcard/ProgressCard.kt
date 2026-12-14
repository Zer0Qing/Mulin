package io.zer0.muse.ui.taskcard

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseProgressBar
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.theme.statusColors

internal enum class ProgressStepState(val labelRes: Int) {
    PENDING(R.string.ux91_planui_pending),
    RUNNING(R.string.task_plan_status_in_progress),
    WAITING(R.string.ux91_planui_waiting),
    DONE(R.string.common_done),
    FAILED(R.string.task_plan_status_failed),
    SKIPPED(R.string.task_plan_status_skipped),
    CANCELLED(R.string.task_plan_status_cancelled),
    TIMED_OUT(R.string.task_plan_status_timed_out),
    PAUSED(R.string.ux91_planui_paused),
    BUDGET_BLOCKED(R.string.ux91_planui_budget_blocked),
    UNKNOWN(R.string.ux91_planui_unknown),
    NEEDS_REVIEW(R.string.ux91_planui_needs_review),
}

internal data class ProgressCardSummary(
    val states: List<ProgressStepState>,
    val settled: Boolean,
    val currentIndex: Int,
    val currentTitle: String? = null,
    val currentState: ProgressStepState? = states.getOrNull(currentIndex),
    val needsReviewCount: Int = 0,
) {
    private val counts = states.groupingBy { it }.eachCount()
    val completed = count(ProgressStepState.DONE)

    fun count(state: ProgressStepState): Int = counts[state] ?: 0
}

@Composable
internal fun ProgressCardHeader(
    title: String,
    summary: ProgressCardSummary,
    actionLabel: String,
    indicator: ProgressHeaderIndicator,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = actionLabel, onClick = onClick)
            .heightIn(min = MuseIconSizes.touchTarget)
            .padding(MuseSpacing.md),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            ProgressCardStatus(summary)
            if (!summary.settled && summary.states.isNotEmpty()) {
                ProgressCardIndicator(summary)
            }
            val currentTitle = summary.currentTitle
            val currentState = summary.currentState
            if (indicator != ProgressHeaderIndicator.EXPANDED && !currentTitle.isNullOrBlank() && currentState != null) {
                Text(
                    text = stringResource(
                        R.string.ux91_planui_current_item,
                        stringResource(currentState.labelRes),
                        currentTitle,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Icon(
            imageVector = when (indicator) {
                ProgressHeaderIndicator.COLLAPSED -> MuseIcons.chevronDown
                ProgressHeaderIndicator.EXPANDED, ProgressHeaderIndicator.SHEET -> MuseIcons.chevronUp
            },
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(MuseIconSizes.iconMedium),
        )
    }
}

internal enum class ProgressHeaderIndicator { COLLAPSED, EXPANDED, SHEET }

@Composable
private fun ProgressCardStatus(summary: ProgressCardSummary) {
    val count = stringResource(R.string.ux91_planui_completed_count, summary.completed, summary.states.size)
    val labels = mutableListOf<String>()
    if (summary.settled && summary.completed < summary.states.size) {
        labels += stringResource(R.string.ux91_planui_ended)
    }
    if (summary.states.isNotEmpty()) labels += count
    val failureCount = summary.count(ProgressStepState.FAILED)
    val timeoutCount = summary.count(ProgressStepState.TIMED_OUT)
    addProgressCount(labels, summary.count(ProgressStepState.SKIPPED), R.string.ux91_planui_skipped_count)
    addProgressCount(labels, failureCount, R.string.ux91_planui_failed_count)
    addProgressCount(labels, timeoutCount, R.string.ux91_planui_timeout_count)
    addProgressCount(labels, summary.count(ProgressStepState.CANCELLED), R.string.ux91_planui_cancelled_count)
    addProgressCount(labels, summary.count(ProgressStepState.UNKNOWN), R.string.ux91_planui_unknown_count)
    addProgressCount(labels, summary.count(ProgressStepState.BUDGET_BLOCKED), R.string.ux91_planui_budget_count)
    if (summary.needsReviewCount > 0) labels += stringResource(R.string.ux91_planui_needs_review)

    if (labels.isNotEmpty()) {
        Text(
            text = labels.joinToString(" · "),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun addProgressCount(labels: MutableList<String>, count: Int, format: Int) {
    if (count > 0) labels += stringResource(format, count)
}

@Composable
private fun ProgressCardIndicator(summary: ProgressCardSummary) {
    val track = MaterialTheme.colorScheme.outlineVariant
    if (summary.states.size in 2..6) {
        Row(
            modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            summary.states.forEachIndexed { index, state ->
                val color = when (state) {
                    ProgressStepState.DONE, ProgressStepState.FAILED, ProgressStepState.TIMED_OUT -> progressStateColor(state)
                    ProgressStepState.RUNNING, ProgressStepState.WAITING ->
                        if (index == summary.currentIndex) progressStateColor(state) else track
                    else -> track
                }
                Box(
                    Modifier.weight(1f)
                        .height(MuseIconSizes.progressStroke)
                        .clip(MuseShapes.pill)
                        .background(color),
                )
            }
        }
    } else {
        MuseProgressBar(
            progress = summary.completed.toFloat() / summary.states.size,
            modifier = Modifier.clearAndSetSemantics {},
            color = MaterialTheme.colorScheme.primary,
            trackColor = track,
        )
    }
}

@Composable
internal fun progressStateColor(state: ProgressStepState): Color = when (state) {
    ProgressStepState.RUNNING, ProgressStepState.WAITING -> MaterialTheme.statusColors.warning
    ProgressStepState.FAILED, ProgressStepState.TIMED_OUT, ProgressStepState.NEEDS_REVIEW -> MaterialTheme.colorScheme.error
    ProgressStepState.DONE -> MaterialTheme.colorScheme.primary
    else -> MaterialTheme.colorScheme.onSurfaceVariant
}

@Composable
internal fun ProgressStateIcon(state: ProgressStepState, modifier: Modifier = Modifier) {
    val icon = when (state) {
        ProgressStepState.PENDING -> MuseIcons.circle
        ProgressStepState.RUNNING -> MuseIcons.play
        ProgressStepState.WAITING -> MuseIcons.clock
        ProgressStepState.DONE -> MuseIcons.check
        ProgressStepState.FAILED, ProgressStepState.NEEDS_REVIEW, ProgressStepState.UNKNOWN -> MuseIcons.alertCircle
        ProgressStepState.SKIPPED -> MuseIcons.arrowRight
        ProgressStepState.CANCELLED -> MuseIcons.x
        ProgressStepState.TIMED_OUT -> MuseIcons.timer
        ProgressStepState.PAUSED -> MuseIcons.pause
        ProgressStepState.BUDGET_BLOCKED -> MuseIcons.alertTriangle
    }
    Icon(icon, contentDescription = null, tint = progressStateColor(state), modifier = modifier.size(MuseIconSizes.iconSmall))
}
