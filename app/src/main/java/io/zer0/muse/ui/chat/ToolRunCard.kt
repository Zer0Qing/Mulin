package io.zer0.muse.ui.chat

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.zer0.muse.ui.common.chat.ConversationReplyProcess
import io.zer0.muse.ui.markdown.CardAction

@Composable
internal fun ToolRunCard(
    projection: ChatReplyTraceProjection,
    expanded: Boolean,
    onToggle: () -> Unit,
    translucentBackground: Boolean,
    combineThinkingAndOperations: Boolean = true,
    modifier: Modifier = Modifier,
    onCardAction: ((String, CardAction) -> Unit)? = null,
    nativeDetails: @Composable () -> Unit = {},
) {
    ConversationReplyProcess(
        process = projection.process,
        combineThinkingAndOperations = combineThinkingAndOperations,
        expanded = expanded,
        onToggle = onToggle,
        translucentBackground = translucentBackground,
        modifier = modifier,
        selfDescribingOperations = projection.detailsById.keys - projection.taskOperationIds,
        operationDetails = { operation ->
            val receipt = projection.detailsById[operation.id]
            if (receipt != null && operation.id !in projection.taskOperationIds) {
                val info = receipt.toolCallInfo ?: return@ConversationReplyProcess
                val messageId = receipt.id.toString()
                ToolCallCard(
                    toolName = info.toolName,
                    arguments = info.arguments,
                    result = info.result,
                    showSearchInitially = projection.detailsById.size == 1,
                    isSuccess = info.isSuccess,
                    budgetBlocked = info.budgetBlocked,
                    durationMs = operation.durationMs ?: info.durationMs,
                    traceOperation = operation,
                    cardId = messageId,
                    onCardAction = onCardAction?.let { handler -> { action -> handler(messageId, action) } },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        nativeDetails = nativeDetails,
    )
}

internal fun formatToolDuration(durationMs: Long): String = io.zer0.muse.ui.common.formatToolDuration(durationMs)
