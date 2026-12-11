package io.zer0.muse.ui.taskcard

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import io.zer0.muse.ui.theme.bodySmallStrong
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseBorderWidth
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.ui.common.chat.ReplyDisclosureHeader
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseProgressBar
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseMotion

/**
 * v1.55: Agent 工作流计划卡。
 *
 * 当 LLM 调用 task_plan 工具创建结构化计划后,在消息流中渲染为可追踪的检查清单。
 * 与 TaskCard 的区别:
 *  - TaskCard 显示工具调用步骤(每步是一个工具调用,自动追踪执行状态)
 *  - PlanCard 显示 LLM 规划的步骤(每步是一个描述性任务,由 LLM 主动更新状态)
 */
@Composable
fun PlanCard(plan: AgentPlan, modifier: Modifier = Modifier) {
    // 历史数据损坏或参数解析失败时不渲染空计划容器。
    if (plan.steps.isEmpty()) return

    var expanded by rememberSaveable(plan.id) { mutableStateOf(false) }
    val (icon, status) = when {
        plan.isAllSucceeded -> MuseIcons.check to R.string.common_done
        plan.failedSteps > 0 -> MuseIcons.alertTriangle to R.string.task_plan_status_failed
        plan.isAllSettled -> MuseIcons.clipboard to R.string.agent_history_run_execution_ended
        plan.inProgressSteps > 0 -> MuseIcons.clock to R.string.task_plan_status_in_progress
        else -> MuseIcons.clipboard to R.string.task_plan_status_pending
    }
    val nextStep = remember(plan.steps) {
        plan.steps.firstOrNull { it.status == AgentPlanStepStatus.IN_PROGRESS }
            ?: plan.steps.firstOrNull { it.status == AgentPlanStepStatus.PENDING }
    }
    val completed = stringResource(R.string.code_more_plan_steps, plan.completedSteps, plan.totalSteps)
    val stateLabel = listOfNotNull(
        completed,
        if (plan.failedSteps > 0) stringResource(R.string.code_more_plan_failed, plan.failedSteps) else stringResource(status),
        nextStep?.let { stringResource(R.string.plan_next_step_label, it.title) },
    ).joinToString(" · ")

    Column(modifier.fillMaxWidth()) {
        ReplyDisclosureHeader(
            title = plan.title,
            leadingIcon = { iconModifier, tint -> Icon(icon, null, iconModifier, tint = tint) },
            expanded = expanded,
            actionLabel = stringResource(if (expanded) R.string.action_collapse else R.string.common_expand),
            onToggle = { expanded = !expanded },
            summary = stringResource(R.string.plan_progress_count, plan.completedSteps, plan.totalSteps),
            stateLabel = stateLabel,
        )
        AnimatedVisibility(
            visible = expanded,
            enter = MuseMotion.expandFadeEnter(),
            exit = MuseMotion.expandFadeExit(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = MusePaddings.inputPadding),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                if (!plan.isAllSettled) {
                    MuseProgressBar(
                        progress = plan.progress,
                        color = MaterialTheme.accentColors.accent,
                        trackColor = MaterialTheme.colorScheme.surfaceContainer,
                        height = MuseIconSizes.progressStroke,
                    )
                }
                plan.steps.forEach { step ->
                    key(step.id) {
                        PlanStepRow(step = step)
                    }
                }
            }
        }
    }
}

@Composable
private fun PlanStepRow(step: AgentPlanStep) {
    val statusLabel = stringResource(step.status.labelRes)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { stateDescription = statusLabel }
            .padding(vertical = MuseSpacing.xs),
        verticalAlignment = Alignment.Top,
    ) {
        // 状态图标
        val (icon, color) = when (step.status) {
            AgentPlanStepStatus.PENDING -> MuseIcons.circle to MaterialTheme.colorScheme.outline
            AgentPlanStepStatus.IN_PROGRESS -> null to MaterialTheme.accentColors.accent
            AgentPlanStepStatus.DONE -> MuseIcons.check to MaterialTheme.colorScheme.primary
            AgentPlanStepStatus.FAILED -> MuseIcons.x to MaterialTheme.colorScheme.error
            AgentPlanStepStatus.SKIPPED -> MuseIcons.play to MaterialTheme.colorScheme.outline
            // Phase 3: 新增终态 — 超时用警示色,取消用弱化色,与 TaskCard 的语义保持一致
            AgentPlanStepStatus.TIMED_OUT -> MuseIcons.alertTriangle to MaterialTheme.colorScheme.error
            AgentPlanStepStatus.CANCELLED -> MuseIcons.x to MaterialTheme.colorScheme.outline
        }

        Box(
            modifier = Modifier
                .size(MuseIconSizes.iconMedium)
                .clip(CircleShape)
                .clearAndSetSemantics {}
                .background(MaterialTheme.colorScheme.surfaceContainer),
            contentAlignment = Alignment.Center,
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = color,
                    modifier = Modifier.size(MuseIconSizes.iconTiny),
                )
            } else {
                MuseSpinner(
                    size = MuseSpacing.md,
                    strokeWidth = MuseBorderWidth.medium,
                    color = color,
                )
            }
        }

        // M-TC4 修复: 原先 Spacer(height(0.dp).padding(horizontal=MuseSpacing.smTight)) 是错误的,
        // height(0.dp) 让 Spacer 无高度,padding 也不生效。改为 width(MuseSpacing.smTight) 做水平间距
        Spacer(Modifier.width(MuseSpacing.smTight))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = step.title,
                style = if (step.status == AgentPlanStepStatus.IN_PROGRESS) {
                    MaterialTheme.typography.bodySmallStrong
                } else {
                    MaterialTheme.typography.bodySmall
                },
                color = if (step.status == AgentPlanStepStatus.DONE) {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (step.description.isNotBlank()) {
                Text(
                    text = step.description,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (step.result.isNotBlank() && step.status == AgentPlanStepStatus.DONE) {
                var resultExpanded by remember(step.title, step.result) { mutableStateOf(false) }
                val longResult = step.result.length > 200
                Text(
                    text = if (resultExpanded || !longResult) step.result else step.result.take(200),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
                    maxLines = if (resultExpanded) Int.MAX_VALUE else 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = if (longResult) {
                        Modifier.clickable { resultExpanded = !resultExpanded }
                    } else {
                        Modifier
                    },
                )
            }
        }
    }
}
