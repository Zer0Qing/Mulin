package io.zer0.muse.ui.taskcard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.tools.DelegationChainTracker
import io.zer0.muse.tools.DelegationOrigin
import io.zer0.muse.tools.DelegationPauseManager
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

internal class DelegationApprovalActions(
    val byMessage: Map<String, List<DelegationPauseManager.PauseRequest>>,
    val progressByMessage: Map<String, List<DelegationChainTracker.ChainNode>>,
    val onDecision: suspend (DelegationPauseManager.PauseRequest, DelegationPauseManager.PauseResponse) -> Boolean,
    val onCancelMember: (String, DelegationOrigin) -> Boolean,
)

@Composable
internal fun rememberDelegationApprovals(
    surface: DelegationOrigin.Surface,
    sessionId: String?,
    assistantId: String? = null,
    decisionHandler: (suspend (DelegationPauseManager.PauseRequest, DelegationPauseManager.PauseResponse) -> Boolean)? = null,
): DelegationApprovalActions {
    val expired = stringResource(R.string.tools_decision_expired)
    val manager = koinInject<DelegationPauseManager>()
    val tracker = koinInject<DelegationChainTracker>()
    val active by manager.activePauses.collectAsStateWithLifecycle()
    val chains by tracker.chains.collectAsStateWithLifecycle()
    return remember(active, chains, surface, sessionId, assistantId, expired, decisionHandler) {
        fun matches(origin: DelegationOrigin): Boolean = origin.surface == surface && origin.sessionId == sessionId &&
            (surface != DelegationOrigin.Surface.AGENT || origin.assistantId == assistantId)
        val scoped = active.values.mapNotNull { request ->
            val origin = request.origin ?: return@mapNotNull null
            if (!matches(origin)) return@mapNotNull null
            origin.anchorMessageId to request
        }.groupBy({ it.first }, { it.second })
        val progress = chains.values.mapNotNull { node ->
            val origin = node.origin ?: return@mapNotNull null
            if (node.finishedAt != null || !matches(origin)) return@mapNotNull null
            origin.anchorMessageId to node
        }.groupBy({ it.first }, { it.second })
        val onDecision: suspend (DelegationPauseManager.PauseRequest, DelegationPauseManager.PauseResponse) -> Boolean =
            decisionHandler ?: { request, response ->
                manager.submitDecisionAndRecord(request.requestId, response, request.origin)
            }
        DelegationApprovalActions(
            scoped,
            progress,
            onDecision = onDecision,
            onCancelMember = manager::cancelActiveTeamMember,
        )
    }
}

@Composable
internal fun DelegationApprovalActions.ForMessage(messageId: String) {
    val scope = rememberCoroutineScope()
    val expired = stringResource(R.string.bot_delegation_expired)
    byMessage[messageId].orEmpty().forEach { request ->
        key(request.requestId, request.origin) {
            var showing by remember { mutableStateOf(false) }
            ExecutionCardSurface(modifier = Modifier.padding(vertical = MuseSpacing.xs)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    Icon(
                        imageVector = MuseIcons.shield,
                        contentDescription = null,
                        tint = MaterialTheme.accentColors.accent,
                        modifier = Modifier.size(MuseIconSizes.iconSmall),
                    )
                    Text(
                        text = stringResource(R.string.delegation_approval_pending_for, request.targetName),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    MuseCapsuleButton(
                        text = stringResource(R.string.agent_task_decision_action),
                        onClick = { showing = true },
                        variant = IosCapsuleButtonVariant.Secondary,
                        fillWidth = false,
                    )
                }
            }
            if (showing) {
                DelegationConfirmDialog(
                    pauseRequest = request,
                    onDismiss = { showing = false },
                    onSubmit = { response ->
                        showing = false
                        scope.launch {
                            if (!onDecision(request, response)) {
                                io.zer0.muse.ui.common.feedback.MuseToast.show(expired)
                            }
                        }
                    },
                )
            }
        }
    }
    val running = progressByMessage[messageId].orEmpty()
    if (running.isNotEmpty()) DelegationChainCard(roots = running, onCancelMember = onCancelMember)
}
