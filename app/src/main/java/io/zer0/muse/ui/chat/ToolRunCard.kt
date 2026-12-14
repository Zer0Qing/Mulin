package io.zer0.muse.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.ui.common.chat.ConversationReplyProcess
import io.zer0.muse.ui.common.chat.ReplyDisclosureHeader
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.markdown.CardAction
import io.zer0.muse.ui.theme.MuseMotion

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
        operationDetails = { operation ->
            val receipt = projection.detailsById[operation.id]
            if (receipt != null && operation.id !in projection.taskOperationIds) {
                ToolRunReceiptDetails(receipt, onCardAction)
            }
        },
        nativeDetails = nativeDetails,
    )
}

@Composable
private fun ToolRunReceiptDetails(message: UIMessage, onCardAction: ((String, CardAction) -> Unit)?) {
    val info = message.toolCallInfo ?: return
    val messageId = message.id.toString()
    var expanded by rememberSaveable(messageId) { mutableStateOf(false) }
    Column {
        ReplyDisclosureHeader(
            title = stringResource(R.string.ux91_traceui_details),
            leadingIcon = { modifier, tint ->
                Icon(MuseIcons.wrench, contentDescription = null, modifier = modifier, tint = tint)
            },
            expanded = expanded,
            actionLabel = stringResource(if (expanded) R.string.ux91_traceui_collapse else R.string.ux91_traceui_expand),
            onToggle = { expanded = !expanded },
        )
        AnimatedVisibility(expanded, enter = MuseMotion.expandFadeEnter(), exit = MuseMotion.expandFadeExit()) {
            ToolCallCard(
                toolName = info.toolName,
                arguments = info.arguments,
                result = info.result,
                isSuccess = info.isSuccess,
                budgetBlocked = info.budgetBlocked,
                durationMs = info.durationMs,
                cardId = messageId,
                onCardAction = onCardAction?.let { handler -> { action -> handler(messageId, action) } },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

internal fun formatToolDuration(durationMs: Long): String = io.zer0.muse.ui.common.formatToolDuration(durationMs)
