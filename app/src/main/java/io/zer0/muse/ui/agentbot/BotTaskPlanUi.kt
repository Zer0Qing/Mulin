package io.zer0.muse.ui.agentbot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotProjection
import io.zer0.muse.data.agentbot.BotCardKind
import io.zer0.muse.data.agentbot.BotCardStatus
import io.zer0.muse.data.agentbot.decodeBotTaskPlanRecord
import io.zer0.muse.tools.ToolDataPrivacy
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.taskcard.AgentPlan
import io.zer0.muse.ui.taskcard.PlanCard
import io.zer0.muse.ui.taskcard.ProgressStepState
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.largeCard

internal data class BotTaskPlanUi(
    val cardId: String,
    val plan: AgentPlan,
    val open: Boolean,
    val inContext: Boolean = true,
) {
    val dockKey: String get() = "card:$cardId"
}

internal fun AgentBotProjection.taskPlans(includeHistory: Boolean = false): List<BotTaskPlanUi> = cards.mapNotNull { card ->
    if (card.kind != BotCardKind.TASK_PLAN) return@mapNotNull null
    val record = decodeBotTaskPlanRecord(card.payloadJson)?.takeIf { it.plan.sessionId == sessionId }
        ?: return@mapNotNull null
    val inContext = record.contextRevision == contextRestartSequence && card.cardId !in hiddenConversationCardIds
    if (!inContext && !includeHistory) return@mapNotNull null
    BotTaskPlanUi(card.cardId, record.plan, inContext && card.status == BotCardStatus.ACTIVE, inContext)
}.sortedWith(compareByDescending<BotTaskPlanUi> { it.plan.createdAt }.thenByDescending { it.cardId })

@Composable
internal fun BotTaskPlanDock(
    latest: BotTaskPlanUi,
    showPlans: Boolean,
    onShowPlans: () -> Unit,
    onOpen: () -> Unit,
    onClose: () -> Unit,
) {
    if (!latest.open) return
    if (!showPlans) {
        TextButton(onClick = onShowPlans, modifier = Modifier.padding(horizontal = MusePaddings.screen)) {
            Text(stringResource(R.string.mu317_newplan_enable))
        }
        return
    }
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = MusePaddings.screen),
        shape = MuseShapes.largeCard,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onOpen, modifier = Modifier.weight(1f)) {
                Text(latest.plan.title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(
                    stringResource(R.string.mu317_newplan_progress, latest.plan.completedSteps, latest.plan.totalSteps),
                    modifier = Modifier.padding(start = MuseSpacing.sm),
                )
            }
            IconButton(onClick = onClose) {
                Icon(MuseIcons.x, contentDescription = stringResource(R.string.mu317_newplan_close))
            }
        }
    }
}

@Composable
internal fun BotTaskPlansDialog(
    plans: List<BotTaskPlanUi>,
    onChange: (BotTaskPlanUi, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.mu317_newplan_view),
        dismissText = stringResource(R.string.common_close),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                plans.forEach { item ->
                    key(item.cardId) {
                        PlanCard(item.plan)
                        TextButton(onClick = { onChange(item, !item.open) }) {
                            Text(stringResource(if (item.open) R.string.mu317_newplan_close else R.string.mu317_newplan_reopen))
                        }
                    }
                }
            }
        },
    )
}

@Composable
internal fun BotTaskPlanUi.toUi106Plan(onChange: (BotTaskPlanUi, Boolean) -> Unit): Ui106BotPlanItem {
    val steps = remember(plan) { plan.displaySteps() }
    return Ui106BotPlanItem(
        key = dockKey,
        createdAt = plan.createdAt,
        title = remember(plan.title) { ToolDataPrivacy.redactText(plan.title).trim() },
        steps = steps.map { if (it.needsReview) ProgressStepState.NEEDS_REVIEW else it.visibleState },
        isOpen = open,
        canRestore = inContext,
        onSetOpen = { if (inContext) onChange(this, it) },
        stepRows = {
            items(steps, key = { it.step.id }) { item ->
                val step = item.step
                val details = remember(step.description, step.result) {
                    listOf(step.description, step.result).filter(String::isNotBlank)
                        .distinct().joinToString("\n").let(ToolDataPrivacy::redactText)
                }
                val state = if (item.needsReview) ProgressStepState.NEEDS_REVIEW else item.visibleState
                Ui106BotPlanStep(
                    title = remember(step.title) { ToolDataPrivacy.redactText(step.title) },
                    state = state,
                    status = stringResource(if (item.needsReview) R.string.ux91_planui_needs_review else state.labelRes),
                    detail = details.takeIf(String::isNotBlank),
                    modifier = Modifier.testTag("ui106_botplan_step_${step.id}"),
                )
            }
        },
    )
}
