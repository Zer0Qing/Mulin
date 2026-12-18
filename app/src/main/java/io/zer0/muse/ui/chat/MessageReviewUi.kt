package io.zer0.muse.ui.chat

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.data.review.MESSAGE_REVIEW_ERROR_CANCELLED
import io.zer0.muse.data.review.MESSAGE_REVIEW_ERROR_REQUEST_FAILED
import io.zer0.muse.data.review.MESSAGE_REVIEW_ERROR_SOURCE_CHANGED
import io.zer0.muse.data.review.MESSAGE_REVIEW_ERROR_SPACE_CHANGED
import io.zer0.muse.data.review.MessageReviewFindingKind
import io.zer0.muse.data.review.MessageReviewHandoff
import io.zer0.muse.data.review.MessageReviewRecord
import io.zer0.muse.data.review.MessageReviewStatus
import io.zer0.muse.data.review.MessageReviewVerdict
import io.zer0.muse.data.review.ReviewCommand
import io.zer0.muse.data.review.ReviewHandoffItem
import io.zer0.muse.data.review.ReviewVerification
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseCheckbox
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing

@StringRes
internal fun messageReviewProblemRes(problem: MessageReviewProblem): Int = when (problem) {
    MessageReviewProblem.IN_FLIGHT -> R.string.message_review_problem_in_flight
    MessageReviewProblem.SOURCE_CHANGED -> R.string.message_review_problem_source_changed
    MessageReviewProblem.SPACE_CHANGED -> R.string.message_review_problem_space_changed
    MessageReviewProblem.TARGET_UNAVAILABLE -> R.string.message_review_problem_target_unavailable
    MessageReviewProblem.HANDOFF_UNAVAILABLE -> R.string.message_review_problem_handoff_unavailable
    MessageReviewProblem.SELF_REVIEW -> R.string.message_review_problem_self_review
    MessageReviewProblem.CROSS_PROVIDER_UNCONFIRMED -> R.string.message_review_problem_cross_unconfirmed
    MessageReviewProblem.MODEL_FAILED -> R.string.message_review_problem_model_failed
    MessageReviewProblem.STORE_FAILED -> R.string.message_review_problem_store_failed
    MessageReviewProblem.CANCELLED -> R.string.message_review_problem_cancelled
}

@StringRes
private fun messageReviewErrorRes(error: String?): Int = when (error) {
    MESSAGE_REVIEW_ERROR_CANCELLED -> R.string.message_review_error_cancelled
    MESSAGE_REVIEW_ERROR_REQUEST_FAILED -> R.string.message_review_error_request_failed
    MESSAGE_REVIEW_ERROR_SPACE_CHANGED -> R.string.message_review_error_space_changed
    MESSAGE_REVIEW_ERROR_SOURCE_CHANGED -> R.string.message_review_error_source_changed
    else -> R.string.message_review_error_request_failed
}

@Composable
private fun reviewSourceLabel(seq: Long, toolName: String?): String {
    val base = stringResource(R.string.message_review_source_ref, seq)
    return if (toolName.isNullOrBlank()) base else "$base · $toolName"
}

@Composable
private fun verificationLabel(verification: ReviewVerification): String = stringResource(
    when (verification) {
        ReviewVerification.PASSED -> R.string.message_review_verification_passed
        ReviewVerification.FAILED -> R.string.message_review_verification_failed
        ReviewVerification.UNVERIFIED -> R.string.message_review_verification_unverified
    },
)

@Composable
private fun verdictLabel(verdict: MessageReviewVerdict): String = stringResource(
    when (verdict) {
        MessageReviewVerdict.CONFIRMED -> R.string.message_review_verdict_confirmed
        MessageReviewVerdict.ISSUES -> R.string.message_review_verdict_issues
        MessageReviewVerdict.UNVERIFIED -> R.string.message_review_verdict_unverified
    },
)

@Composable
private fun findingKindLabel(kind: MessageReviewFindingKind): String = stringResource(
    when (kind) {
        MessageReviewFindingKind.AGREEMENT -> R.string.message_review_finding_agreement
        MessageReviewFindingKind.DISAGREEMENT -> R.string.message_review_finding_disagreement
        MessageReviewFindingKind.UNVERIFIED -> R.string.message_review_finding_unverified
    },
)

/**
 * 复核预览：目标助手/供应商、跨供应商发送范围、只读说明和最小交接内容。
 * 跨供应商时默认不勾选确认，必须用户主动勾选后才能点发送。
 */
@Composable
internal fun MessageReviewPreviewDialog(
    draft: MessageReviewDraft,
    submitting: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (Boolean) -> Unit,
) {
    var crossAcknowledged by remember(
        draft.targetAssistantId,
        draft.scope.targetProviderId,
        draft.scope.targetModelId,
        draft.handoff.digest,
    ) { mutableStateOf(false) }
    var expanded by remember(draft.handoff.digest) { mutableStateOf(false) }
    val confirmEnabled = !submitting && (!draft.scope.crossProvider || crossAcknowledged)
    val unknownSourceProvider = stringResource(R.string.message_review_source_provider_unknown)
    val sourceProviderLabel = draft.scope.sourceProviderName.ifBlank { unknownSourceProvider }
    MuseDialog(
        onDismissRequest = { if (!submitting) onDismiss() },
        title = stringResource(R.string.message_review_preview_title),
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                Text(
                    text = stringResource(
                        R.string.message_review_reviewer_value,
                        draft.targetAssistantName,
                        draft.scope.targetProviderName,
                        draft.scope.targetModelName,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.message_review_source_value, draft.source.sourceSeq),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = if (draft.scope.crossProvider) {
                        stringResource(
                            R.string.message_review_scope_cross,
                            sourceProviderLabel,
                            draft.scope.targetProviderName,
                            draft.scope.targetProviderHost,
                        )
                    } else {
                        stringResource(
                            R.string.message_review_scope_same,
                            draft.scope.targetProviderName,
                            draft.scope.targetModelName,
                        )
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (draft.scope.crossProvider) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                Text(
                    text = stringResource(R.string.message_review_readonly),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = stringResource(R.string.message_review_content_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                MessageReviewHandoffSummary(handoff = draft.handoff, expanded = expanded)
                MuseTextAction(
                    text = stringResource(
                        if (expanded) R.string.message_review_collapse else R.string.message_review_expand,
                    ),
                    onClick = { expanded = !expanded },
                    enabled = !submitting,
                )
                if (draft.scope.crossProvider) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MuseCheckbox(
                            checked = crossAcknowledged,
                            onCheckedChange = { crossAcknowledged = it },
                            enabled = !submitting,
                        )
                        Text(
                            text = stringResource(
                                R.string.message_review_cross_ack,
                                draft.scope.targetProviderName,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        },
        confirmText = if (submitting) {
            stringResource(R.string.message_review_sending)
        } else {
            stringResource(R.string.message_review_confirm, draft.targetAssistantName)
        },
        onConfirm = { if (confirmEnabled) onConfirm(crossAcknowledged) },
        confirmEnabled = confirmEnabled,
        dismissText = stringResource(R.string.message_review_cancel),
        onDismiss = { if (!submitting) onDismiss() },
    )
}

/** 最小交接内容的可展开摘要；预览对话框和原会话复核卡片共用。 */
@Composable
internal fun MessageReviewHandoffSummary(
    handoff: MessageReviewHandoff,
    expanded: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
    ) {
        HandoffTextSection(
            label = stringResource(R.string.message_review_goal),
            items = listOfNotNull(handoff.goal),
            expanded = expanded,
        )
        HandoffTextSection(
            label = stringResource(R.string.message_review_constraints),
            items = handoff.constraints,
            expanded = expanded,
        )
        HandoffTextSection(
            label = stringResource(R.string.message_review_files),
            items = handoff.files,
            expanded = expanded,
        )
        HandoffTextSection(
            label = stringResource(R.string.message_review_completed),
            items = handoff.completed,
            expanded = expanded,
        )
        HandoffTextSection(
            label = stringResource(R.string.message_review_pending),
            items = handoff.pending,
            expanded = expanded,
        )
        HandoffCommandsSection(commands = handoff.commands, expanded = expanded)
        if (handoff.sourceMessageExcerpt.isNotBlank()) {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
                Text(
                    text = stringResource(R.string.message_review_source_excerpt),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = if (expanded) {
                        handoff.sourceMessageExcerpt
                    } else {
                        handoff.sourceMessageExcerpt.take(160)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = if (expanded) Int.MAX_VALUE else 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (handoff.omittedCount > 0) {
            Text(
                text = stringResource(R.string.message_review_omitted, handoff.omittedCount),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun HandoffTextSection(
    label: String,
    items: List<ReviewHandoffItem>,
    expanded: Boolean,
) {
    val shown = if (expanded) items else items.take(2)
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (shown.isEmpty()) {
            Text(
                text = stringResource(R.string.message_review_none),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            shown.forEach { item ->
                val verification = item.verification?.let { " · " + verificationLabel(it) }.orEmpty()
                val source = reviewSourceLabel(item.source.seq, item.source.toolName)
                Text(
                    text = "• ${item.text}$verification [$source]",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (expanded && item.detail.isNotBlank() && item.detail != item.text) {
                    Text(
                        text = item.detail,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (!expanded && items.size > shown.size) {
                Text(
                    text = stringResource(R.string.message_review_omitted, items.size - shown.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun HandoffCommandsSection(commands: List<ReviewCommand>, expanded: Boolean) {
    val shown = if (expanded) commands else commands.take(3)
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
        Text(
            text = stringResource(R.string.message_review_commands),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (shown.isEmpty()) {
            Text(
                text = stringResource(R.string.message_review_none),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            shown.forEach { command ->
                val exit = command.exitCode?.let {
                    stringResource(R.string.message_review_exit_code, it)
                } ?: stringResource(R.string.message_review_no_exit_code)
                val verification = verificationLabel(command.verification)
                val source = reviewSourceLabel(command.source.seq, command.source.toolName)
                Text(
                    text = "• ${command.command.take(300)} → $exit · $verification [$source]",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (expanded && command.detail.isNotBlank()) {
                    Text(
                        text = command.detail,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (!expanded && commands.size > shown.size) {
                Text(
                    text = stringResource(R.string.message_review_omitted, commands.size - shown.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * 原会话内、源消息下方的复核结果卡片。
 *
 * 分歧默认露出（最多两条），其余意见与交接依据可展开；进行中/失败也在这里显示。
 */
@Composable
internal fun MessageReviewResultCard(
    record: MessageReviewRecord,
    modifier: Modifier = Modifier,
) {
    var expanded by remember(record.id) { mutableStateOf(false) }
    Surface(
        shape = MuseShapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            Text(
                text = stringResource(R.string.message_review_card_title, record.targetAssistantName),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = if (record.crossProvider) {
                    stringResource(
                        R.string.message_review_card_route_cross,
                        record.targetAssistantName,
                        record.targetProviderName,
                        record.targetModelName,
                    )
                } else {
                    stringResource(
                        R.string.message_review_card_route,
                        record.targetAssistantName,
                        record.targetProviderName,
                        record.targetModelName,
                    )
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            when (record.status) {
                MessageReviewStatus.RUNNING -> Text(
                    text = stringResource(R.string.message_review_card_running, record.targetAssistantName),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                MessageReviewStatus.FAILED -> Text(
                    text = stringResource(messageReviewErrorRes(record.error)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                MessageReviewStatus.DONE -> {
                    val result = record.result
                    if (result == null) {
                        Text(
                            text = stringResource(R.string.message_review_error_request_failed),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else {
                        Text(
                            text = verdictLabel(result.verdict),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = result.summary,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = if (expanded) Int.MAX_VALUE else 4,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val disagreements = result.findings.filter {
                            it.kind == MessageReviewFindingKind.DISAGREEMENT
                        }
                        if (disagreements.isNotEmpty()) {
                            Text(
                                text = stringResource(R.string.message_review_finding_disagreement) +
                                    " (${disagreements.size})",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                            (if (expanded) disagreements else disagreements.take(2)).forEach { finding ->
                                Text(
                                    text = "• ${finding.summary}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                if (finding.sources.isNotEmpty()) {
                                    Text(
                                        text = finding.sources.joinToString(" · "),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            if (!expanded && disagreements.size > 2) {
                                Text(
                                    text = stringResource(
                                        R.string.message_review_omitted,
                                        disagreements.size - 2,
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (expanded) {
                            result.findings
                                .filter { it.kind != MessageReviewFindingKind.DISAGREEMENT }
                                .forEach { finding ->
                                    Text(
                                        text = "[${findingKindLabel(finding.kind)}] ${finding.summary}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    if (finding.sources.isNotEmpty()) {
                                        Text(
                                            text = finding.sources.joinToString(" · "),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                        }
                    }
                    Text(
                        text = stringResource(
                            R.string.message_review_verification_counts,
                            record.handoff.passedCommands,
                            record.handoff.failedCommands,
                            record.handoff.unverifiedCommands,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    MuseTextAction(
                        text = stringResource(
                            if (expanded) R.string.message_review_collapse else R.string.message_review_expand,
                        ),
                        onClick = { expanded = !expanded },
                    )
                    if (expanded) {
                        MessageReviewHandoffSummary(handoff = record.handoff, expanded = true)
                    }
                }
            }
        }
    }
}
