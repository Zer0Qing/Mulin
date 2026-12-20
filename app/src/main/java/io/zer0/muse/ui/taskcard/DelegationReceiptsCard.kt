package io.zer0.muse.ui.taskcard

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.ai.core.DelegationCallReceipt
import io.zer0.ai.core.DelegationCallState
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.ui.chat.copyChatText
import io.zer0.muse.ui.common.animation.MuseInkGlyph
import io.zer0.muse.ui.common.animation.MuseThinkingGlyphSize
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.AssistantAvatar
import io.zer0.muse.ui.markdown.MarkdownText
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DelegationReceiptsCard(
    receipts: List<DelegationCallReceipt>,
    modifier: Modifier = Modifier,
    onApprove: (() -> Unit)? = null,
    onReject: (() -> Unit)? = null,
    onRetryMember: ((String) -> Unit)? = null,
    secondsLeft: StateFlow<Int>? = null,
    countdownPaused: Boolean = false,
    memberContent: @Composable (DelegationCallReceipt) -> Unit = {},
) {
    if (receipts.isEmpty()) return
    val repository: AssistantRepository = koinInject()
    val assistants by repository.observeAll.collectAsStateWithLifecycle(initialValue = emptyList())
    val settings: SettingsRepository = koinInject()
    val providers by settings.providersFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val colors = MaterialTheme.colorScheme
    val completed = receipts.count { it.state == DelegationCallState.COMPLETED }
    val pending = receipts.count { it.state == DelegationCallState.AWAITING_APPROVAL || it.state == DelegationCallState.RUNNING }
    val abnormal = receipts.size - completed - pending
    val heading = when {
        completed > 0 && abnormal > 0 && pending == 0 -> stringResource(R.string.delegation_reply_partial, completed, abnormal)
        else -> stringResource(R.string.delegation_reply_members, receipts.size)
    }
    val allDoneClean = pending == 0 && abnormal == 0 && completed == receipts.size
    var expanded by remember { mutableStateOf(!allDoneClean) }
    var userToggled by remember { mutableStateOf(false) }
    LaunchedEffect(allDoneClean) {
        if (!userToggled) expanded = !allDoneClean
    }
    var selectedKey by remember { mutableStateOf<String?>(null) }
    val selected = selectedKey?.let { key ->
        receipts.withIndex().firstOrNull { (index, it) ->
            "$index:${it.assistantId.orEmpty()}:${it.task.hashCode()}:${it.retryNodeId.orEmpty()}" == key
        }?.value
    }
    ExecutionCardSurface(modifier = modifier) {
        ExecutionCardHeader(
            icon = MuseIcons.hierarchy,
            title = heading,
            trailing = {
                Icon(
                    imageVector = if (expanded) MuseIcons.chevronUp else MuseIcons.chevronDown,
                    contentDescription = stringResource(if (expanded) R.string.action_collapse else R.string.common_expand),
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(MuseIconSizes.iconSmallTiny),
                )
            },
            modifier = Modifier
                .heightIn(min = MuseIconSizes.touchTarget)
                .clip(MuseShapes.small)
                .clickable(role = Role.Button) {
                    userToggled = true
                    expanded = !expanded
                },
        )
        if (expanded) {
            receipts.forEachIndexed { index, receipt ->
                val memberKey = "$index:${receipt.assistantId.orEmpty()}:${receipt.task.hashCode()}:${receipt.retryNodeId.orEmpty()}"
                androidx.compose.runtime.key(memberKey) {
                    val assistant = assistants.firstOrNull { it.id == receipt.assistantId }
                    val providerId = receipt.actualRequest?.providerId ?: receipt.expectedProviderId
                    val provider = providers.firstOrNull { it.id == providerId }?.displayName
                    DelegationReceiptRow(
                        receipt,
                        assistant,
                        provider,
                        onOpen = { selectedKey = memberKey },
                        onRetry = receipt.retryNodeId?.let { node -> onRetryMember?.let { retry -> { retry(node) } } },
                        memberContent = { memberContent(receipt) },
                    )
                }
            }
            if (receipts.any { it.state == DelegationCallState.AWAITING_APPROVAL } && onApprove != null && onReject != null) {
                val remainingSeconds = secondsLeft?.collectAsStateWithLifecycle()?.value
                if (countdownPaused) {
                    Text(
                        text = stringResource(R.string.tool_approval_countdown_paused),
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                    )
                } else if (remainingSeconds != null) {
                    Text(
                        text = stringResource(R.string.tool_approval_countdown, remainingSeconds),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (remainingSeconds <= 10) colors.error else colors.onSurfaceVariant,
                    )
                }
                ExecutionApprovalButtonRow(
                    rejectText = stringResource(R.string.delegation_reply_reject),
                    approveText = stringResource(R.string.delegation_reply_approve),
                    onReject = onReject,
                    onApprove = onApprove,
                )
            }
        }
    }
    selected?.let { receipt ->
        MuseDialog(
            onDismissRequest = { selectedKey = null },
            title = receipt.assistantName ?: stringResource(R.string.delegation_reply_member_unavailable),
            confirmText = stringResource(R.string.common_close),
            onConfirm = { selectedKey = null },
            content = {
                SelectionContainer {
                    val body = receipt.result ?: receipt.error ?: delegationReceiptReason(receipt).orEmpty()
                    MarkdownText(
                        text = body,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            },
        )
    }
}

@Composable
private fun DelegationReceiptRow(
    receipt: DelegationCallReceipt,
    assistant: AssistantEntity?,
    provider: String?,
    onOpen: () -> Unit,
    onRetry: (() -> Unit)?,
    memberContent: @Composable () -> Unit,
) {
    val label = stringResource(
        if (receipt.executionUncertain) R.string.delegation_outcome_unconfirmed else receipt.state.label(),
    )
    val colors = MaterialTheme.colorScheme
    val reason = delegationReceiptReason(receipt)
    Row(
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        verticalAlignment = Alignment.Top,
    ) {
        if (assistant != null) {
            AssistantAvatar(assistant = assistant, avatarSize = MuseIconSizes.iconLarge)
        } else {
            Icon(MuseIcons.user, null, modifier = Modifier.size(MuseIconSizes.iconLarge))
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.tinyGap),
        ) {
            Text(
                receipt.assistantName ?: assistant?.name ?: stringResource(R.string.delegation_reply_member_unavailable),
                style = MaterialTheme.typography.titleSmall,
            )
            val isErrorState = receipt.state in setOf(
                DelegationCallState.FAILED,
                DelegationCallState.TIMED_OUT,
                DelegationCallState.APPROVAL_FAILED,
            )
            val statusColor = if (isErrorState) colors.error else colors.onSurfaceVariant
            Row(
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (receipt.state == DelegationCallState.RUNNING) {
                    MuseInkGlyph(Modifier.size(MuseThinkingGlyphSize), color = statusColor)
                } else {
                    Icon(receipt.state.icon(), null, tint = statusColor, modifier = Modifier.size(MuseIconSizes.iconSmall))
                }
                Text(
                    text = label,
                    color = statusColor,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (receipt.task.isNotBlank()) {
                Text(receipt.task, style = MaterialTheme.typography.bodySmall)
            }
            val model = delegationReceiptModel(receipt, provider)
            if (model != null) {
                Text(model, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            }
            if (reason != null) {
                Text(reason, style = MaterialTheme.typography.bodySmall, color = statusColor)
            }
            val hasCompletedResult = receipt.state == DelegationCallState.COMPLETED && !receipt.result.isNullOrBlank()
            val hasFailedActions = receipt.state == DelegationCallState.FAILED && reason != null
            if (hasCompletedResult || hasFailedActions || onRetry != null) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    if (hasCompletedResult) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.delegation_reply_open_result),
                            modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                            variant = IosCapsuleButtonVariant.Secondary,
                            fillWidth = false,
                            onClick = onOpen,
                        )
                    } else if (hasFailedActions) {
                        if (!receipt.error.isNullOrBlank() && receipt.error != reason) {
                            MuseCapsuleButton(
                                text = stringResource(R.string.delegation_reply_open_reason),
                                modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                                variant = IosCapsuleButtonVariant.Secondary,
                                fillWidth = false,
                                onClick = onOpen,
                            )
                        }
                        val context = LocalContext.current
                        val scope = rememberCoroutineScope()
                        MuseCapsuleButton(
                            text = stringResource(R.string.delegation_reply_copy_reason),
                            modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                            variant = IosCapsuleButtonVariant.Secondary,
                            fillWidth = false,
                            onClick = { scope.launch { copyChatText(context, reason) } },
                        )
                    }
                    if (onRetry != null) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.delegation_retry_member),
                            onClick = onRetry,
                            modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                            variant = IosCapsuleButtonVariant.Secondary,
                            fillWidth = false,
                        )
                    }
                }
            }
            memberContent()
        }
    }
}

@Composable
internal fun delegationReceiptModel(receipt: DelegationCallReceipt, provider: String?): String? {
    val actual = receipt.actualRequest
    val modelId = actual?.modelId ?: receipt.expectedModel ?: return null
    val model = provider?.let { stringResource(R.string.delegation_reply_provider_model, it, modelId) } ?: modelId
    return stringResource(
        if (actual != null) R.string.delegation_reply_actual_model else R.string.delegation_reply_expected_model,
        model,
    )
}

@Composable
private fun delegationReceiptReason(receipt: DelegationCallReceipt): String? = when (receipt.state) {
    DelegationCallState.REJECTED -> stringResource(R.string.delegation_reply_rejected_reason)
    DelegationCallState.APPROVAL_FAILED -> stringResource(R.string.delegation_reply_approval_reason)
    DelegationCallState.CANCELLED -> stringResource(R.string.delegation_reply_cancel_reason)
    DelegationCallState.TIMED_OUT -> stringResource(R.string.delegation_reply_timeout_reason)
    DelegationCallState.FAILED -> receipt.httpCode?.let {
        stringResource(R.string.delegation_reply_http_reason, it)
    } ?: stringResource(R.string.delegation_reply_failed_reason)
    DelegationCallState.AWAITING_APPROVAL, DelegationCallState.RUNNING,
    DelegationCallState.COMPLETED, DelegationCallState.POLICY_BLOCKED,
    -> null
}

private fun DelegationCallState.label() = when (this) {
    DelegationCallState.AWAITING_APPROVAL -> R.string.delegation_reply_awaiting
    DelegationCallState.RUNNING -> R.string.delegation_status_running
    DelegationCallState.COMPLETED -> R.string.common_done
    DelegationCallState.REJECTED -> R.string.delegation_reply_rejected
    DelegationCallState.POLICY_BLOCKED -> R.string.delegation_reply_blocked
    DelegationCallState.APPROVAL_FAILED -> R.string.delegation_reply_approval_failed
    DelegationCallState.FAILED -> R.string.delegation_reply_failed
    DelegationCallState.CANCELLED -> R.string.delegation_reply_cancelled
    DelegationCallState.TIMED_OUT -> R.string.delegation_reply_timed_out
}

private fun DelegationCallState.icon() = when (this) {
    DelegationCallState.AWAITING_APPROVAL -> MuseIcons.shield
    DelegationCallState.RUNNING -> MuseIcons.hierarchy
    DelegationCallState.COMPLETED -> MuseIcons.circleCheck
    DelegationCallState.REJECTED -> MuseIcons.x
    DelegationCallState.POLICY_BLOCKED -> MuseIcons.lock
    DelegationCallState.APPROVAL_FAILED -> MuseIcons.alertTriangle
    DelegationCallState.FAILED -> MuseIcons.alertCircle
    DelegationCallState.CANCELLED -> MuseIcons.pause
    DelegationCallState.TIMED_OUT -> MuseIcons.clock
}
