package io.zer0.muse.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.chat.PendingToolCallStore
import io.zer0.muse.chat.ToolRecoveryKey
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.bodyMediumEmphasis

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatToolRecoveryPanel(
    sessionId: String,
    batches: List<ChatToolRecoverySummary>,
    messages: List<UIMessage>,
    viewModel: ChatViewModel,
    modifier: Modifier = Modifier,
) {
    var selectedKey by remember(sessionId) { mutableStateOf<ToolRecoveryKey?>(null) }
    var discardKey by remember(sessionId) { mutableStateOf<ToolRecoveryKey?>(null) }
    var reviewKey by remember(sessionId) { mutableStateOf<ToolRecoveryKey?>(null) }
    val batch = batches.firstOrNull { it.key == selectedKey }
        ?: batches.firstOrNull { it.unknownResults > 0 && it.canResume(messages) }
        ?: batches.firstOrNull { it.assistantId != null && it.canResume(messages) }
        ?: batches.firstOrNull { it.canResume(messages) }
        ?: batches.firstOrNull()
        ?: return
    val action = batch.replyRecoveryAction(messages)
    val resumeLabel = when (action) {
        ReplyToolRecoveryAction.REVIEW_UNKNOWN, ReplyToolRecoveryAction.REVIEW_OTHER_REPLY -> null
        ReplyToolRecoveryAction.CONFIRM_INSTALL -> R.string.ux89_reply_confirm_install
        ReplyToolRecoveryAction.USE_SAVED_RESULTS -> R.string.ux89_reply_use_saved_results
        ReplyToolRecoveryAction.COMPLETE_BODY -> R.string.chat_reply_missing_retry
    }
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        shape = MuseShapes.medium,
        modifier = modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Column(Modifier.padding(MusePaddings.itemGap), verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap)) {
            Text(stringResource(R.string.chat_tool_resume_title), style = MaterialTheme.typography.bodyMediumEmphasis)
            Text(
                stringResource(R.string.chat_tool_resume_summary, batch.savedResults, batch.recordCount),
                style = MaterialTheme.typography.bodySmall,
            )
            if (batch.unknownResults > 0) {
                Text(stringResource(R.string.chat_tool_resume_unknown), style = MaterialTheme.typography.bodySmall)
            }
            if (action == ReplyToolRecoveryAction.CONFIRM_INSTALL) {
                Text(stringResource(R.string.chat_tool_resume_install), style = MaterialTheme.typography.bodySmall)
            }
            if (!batch.canResume(messages)) {
                Text(stringResource(R.string.chat_tool_resume_other_branch), style = MaterialTheme.typography.bodySmall)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(MusePaddings.itemGap)) {
                if (resumeLabel != null) {
                    MuseCapsuleButton(
                        text = stringResource(resumeLabel),
                        onClick = {
                            val current = viewModel.snapshot.streamState.toolRecovery.firstOrNull { it.key == batch.key }
                            if (current?.replyRecoveryAction(viewModel.messages.value) == action) {
                                viewModel.resumePendingToolCalls(sessionId, batch.key)
                            }
                        },
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                        labelMaxLines = Int.MAX_VALUE,
                    )
                }
                MuseCapsuleButton(
                    text = stringResource(recoveryReviewLabel(batch)),
                    onClick = { reviewKey = batch.key },
                    variant = IosCapsuleButtonVariant.Text,
                    fillWidth = false,
                    labelMaxLines = Int.MAX_VALUE,
                )
                if (action != ReplyToolRecoveryAction.REVIEW_UNKNOWN) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.chat_pending_tools_discard),
                        onClick = { discardKey = batch.key },
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                    )
                }
                if (batches.size > 1) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.chat_tool_resume_next, batches.indexOf(batch) + 1, batches.size),
                        onClick = { selectedKey = batches[(batches.indexOf(batch) + 1) % batches.size].key },
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                    )
                }
            }
        }
    }
    discardKey?.takeIf { key -> batches.any { it.key == key && it.unknownResults == 0 } }?.let { key ->
        MuseDialog(
            onDismissRequest = { discardKey = null },
            title = stringResource(R.string.chat_pending_tools_discard_confirm_title),
            content = { Text(stringResource(R.string.chat_pending_tools_discard_confirm_msg)) },
            confirmText = stringResource(R.string.chat_pending_tools_discard),
            destructive = true,
            onConfirm = {
                val current = viewModel.snapshot.streamState.toolRecovery.firstOrNull { it.key == key }
                if (current?.unknownResults == 0) viewModel.discardPendingToolCalls(sessionId, key)
                discardKey = null
            },
        )
    }
    batches.firstOrNull { it.key == reviewKey }?.let { reviewed ->
        ChatToolRecoveryResults(viewModel, sessionId, reviewed, onDismiss = { reviewKey = null })
    }
}

private fun recoveryReviewLabel(batch: ChatToolRecoverySummary): Int =
    if (batch.unknownResults > 0) R.string.ux89_reply_review_outcome else R.string.chat_tool_resume_review

@Composable
private fun ChatToolRecoveryResults(viewModel: ChatViewModel, sessionId: String, batch: ChatToolRecoverySummary, onDismiss: () -> Unit) {
    val key = batch.key
    var loaded by remember(sessionId, key) { mutableStateOf(false) }
    val results by produceState<List<PendingToolCallStore.PendingToolCall>?>(null, sessionId, key) {
        value = viewModel.readToolRecovery(sessionId, key)
        loaded = true
    }
    val resources = LocalContext.current.resources
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(recoveryReviewLabel(batch)),
        dismissText = if (batch.unknownResults > 0) stringResource(R.string.common_close) else null,
        confirmText = stringResource(
            if (batch.unknownResults > 0) R.string.chat_pending_tools_discard else R.string.common_close,
        ),
        destructive = batch.unknownResults > 0,
        onConfirm = if (batch.unknownResults > 0) {
            {
                viewModel.discardPendingToolCalls(sessionId, key)
                onDismiss()
            }
        } else {
            onDismiss
        },
        content = {
            val records = results
            if (records == null) {
                Text(stringResource(if (loaded) R.string.chat_tool_resume_read_failed else R.string.chat_tool_resume_loading))
            } else {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap)) {
                    records.forEach { record ->
                        val result = when {
                            record.hasUnknownOutcome() -> stringResource(R.string.chat_tool_resume_result_unknown)
                            record.result != null -> record.result
                            record.executionState == PendingToolCallStore.APPROVAL_PENDING ->
                                stringResource(R.string.chat_tool_resume_waiting)
                            else -> stringResource(R.string.chat_tool_resume_not_run)
                        }
                        Text(ToolCallVisuals.labelFor(record.toolName, resources), style = MaterialTheme.typography.bodyMediumEmphasis)
                        Text(result, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
    )
}
