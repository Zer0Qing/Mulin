package io.zer0.muse.ui.taskcard

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.museDividerStartIndent
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.bodyMediumStrong

@Composable
fun PlanCard(plan: AgentPlan, modifier: Modifier = Modifier) {
    if (plan.steps.isEmpty()) return

    var expanded by rememberSaveable(plan.revision) { mutableStateOf(false) }
    val steps = remember(plan) { plan.displaySteps() }
    val currentIndex = plan.currentStepIndex()
    val current = steps.getOrNull(currentIndex)
    val summary = ProgressCardSummary(
        states = steps.map { it.visibleState },
        settled = plan.isAllSettled,
        currentIndex = currentIndex,
        currentTitle = current?.step?.title,
        currentState = current?.visibleState,
        needsReviewCount = steps.count { it.needsReview },
    )

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MuseShapes.extraLarge,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column {
            ProgressCardHeader(
                title = plan.title,
                summary = summary,
                actionLabel = stringResource(if (expanded) R.string.action_collapse else R.string.common_expand),
                indicator = if (expanded) ProgressHeaderIndicator.EXPANDED else ProgressHeaderIndicator.COLLAPSED,
                onClick = { expanded = !expanded },
            )
            AnimatedVisibility(
                visible = expanded,
                enter = MuseMotion.expandFadeEnter(),
                exit = MuseMotion.expandFadeExit(),
            ) {
                Column(Modifier.fillMaxWidth().padding(bottom = MuseSpacing.xs)) {
                    MuseDivider(
                        modifier = Modifier.padding(horizontal = MuseSpacing.md),
                        startIndent = museDividerStartIndent(hasLeading = false),
                    )
                    steps.forEach { step ->
                        key(plan.revision, step.step.id) { PlanStepRow(step) }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlanStepRow(item: AgentPlanDisplayStep) {
    val step = item.step
    var showResult by rememberSaveable { mutableStateOf(false) }
    val resultLabel = stringResource(R.string.ux91_planui_view_result)
    val status = item.visibleState
    val distinguishResult = status == ProgressStepState.FAILED || status == ProgressStepState.TIMED_OUT ||
        status == ProgressStepState.CANCELLED || status == ProgressStepState.SKIPPED
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (step.result.isNotBlank()) {
                    Modifier.clickable(role = Role.Button, onClickLabel = resultLabel) { showResult = true }
                } else {
                    Modifier
                },
            )
            .heightIn(min = MuseIconSizes.touchTarget)
            .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        verticalAlignment = Alignment.Top,
    ) {
        ProgressStateIcon(status)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
            Text(step.title, style = MaterialTheme.typography.bodyMediumStrong)
            PlanStepStatusText(item)
            if (step.description.isNotBlank()) {
                Text(step.description, style = MaterialTheme.typography.bodySmall)
            }
            if (step.result.isNotBlank()) {
                if (distinguishResult) {
                    Text(
                        text = step.result,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = resultLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
    if (showResult && step.result.isNotBlank()) {
        MuseDialog(
            onDismissRequest = { showResult = false },
            title = step.title,
            dismissText = stringResource(R.string.common_close),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    PlanStepStatusText(item)
                    Text(step.result, style = MaterialTheme.typography.bodyMedium)
                }
            },
        )
    }
}

@Composable
private fun PlanStepStatusText(item: AgentPlanDisplayStep) {
    Text(
        text = stringResource(item.visibleState.labelRes),
        style = MaterialTheme.typography.labelMedium,
        color = when (item.visibleState) {
            ProgressStepState.FAILED, ProgressStepState.TIMED_OUT -> MaterialTheme.colorScheme.error
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        },
    )
    if (item.needsReview) {
        Text(
            text = stringResource(R.string.ux91_planui_needs_review),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

@Composable
internal fun MessagePlanCards(plans: List<AgentPlan>, modifier: Modifier = Modifier) {
    plans.forEach { plan ->
        key(plan.revision) { PlanCard(plan, modifier) }
    }
}
