package io.zer0.muse.ui.chat

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import io.zer0.muse.ui.common.chat.ConversationReplyProcess
import io.zer0.muse.ui.common.chat.ReplyProcessExpansion
import io.zer0.muse.ui.markdown.CardAction

private val SEARCH_RECEIPT_TOOLS = setOf("web_search", "search")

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
    expansion: ReplyProcessExpansion? = null,
    onExpansionChange: ((ReplyProcessExpansion) -> Unit)? = null,
    stateKey: String? = null,
    showProcessResults: Boolean = true,
) {
    // 单次搜索无正文时沿用「展开即见来源列表」的既有偏好，其余步骤默认收起。
    val defaultExpandedOperationIds = remember(projection.detailsById) {
        if (projection.detailsById.size == 1) {
            projection.detailsById.entries.single().let { (operationId, receipt) ->
                val toolName = receipt.toolCallInfo?.toolName
                if (toolName in SEARCH_RECEIPT_TOOLS) setOf(operationId) else emptySet()
            }
        } else {
            emptySet()
        }
    }
    ConversationReplyProcess(
        process = projection.process,
        combineThinkingAndOperations = combineThinkingAndOperations,
        expanded = expanded,
        onToggle = onToggle,
        translucentBackground = translucentBackground,
        modifier = modifier,
        selfDescribingOperations = projection.detailsById.keys - projection.taskOperationIds,
        operationDetails = { operation, disclosure ->
            val receipt = projection.detailsById[operation.id]
            val info = receipt?.toolCallInfo
            if (receipt != null && operation.id !in projection.taskOperationIds && info != null) {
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
                    compactEmbedded = true,
                    showResultInProcess = showProcessResults,
                    expandedState = disclosure.expanded,
                    onExpandedChange = disclosure.onExpandedChange,
                )
                true
            } else {
                false
            }
        },
        nativeDetails = nativeDetails,
        expansion = expansion,
        onExpansionChange = onExpansionChange,
        stateKey = stateKey,
        defaultExpandedOperationIds = defaultExpandedOperationIds,
    )
}

internal fun formatToolDuration(durationMs: Long): String = io.zer0.muse.ui.common.formatToolDuration(durationMs)
