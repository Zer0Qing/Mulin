package io.zer0.muse.ui.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.chat.PendingToolCallStore
import io.zer0.muse.chat.PendingToolCallStore.PendingToolCall
import io.zer0.muse.chat.ToolRecoveryKey
import io.zer0.muse.chat.recoveryKey
import io.zer0.muse.data.session.MessageMarkers
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.tools.PluginMarketToolsRegistrar.Companion.TOOL_MARKET_INSTALL

@ConsistentCopyVisibility
data class ChatToolRecoverySummary internal constructor(
    val key: ToolRecoveryKey,
    val assistantId: String?,
    val questionId: String?,
    val recordCount: Int,
    val savedResults: Int,
    val unknownResults: Int,
    val pendingInstall: Boolean,
    internal val verifiedCallIds: Set<String> = emptySet(),
    internal val unhandledApproval: Boolean = false,
) {
    internal fun canResume(messages: List<UIMessage>): Boolean {
        if (assistantId == null) return messages.none { it.role == MessageRole.USER }
        val question = messages.indexOfLast { it.role == MessageRole.USER }
        if (questionId != null && messages.getOrNull(question)?.id?.toString() != questionId) return false
        val lastReply = messages.subList(question + 1, messages.size).lastOrNull {
            it.role == MessageRole.ASSISTANT && it.toolCallInfo == null && it.callReceipt == null
        }
        return lastReply?.id?.toString() == assistantId || (lastReply == null && questionId != null)
    }
}

internal data class ChatToolRecoveryBatch(
    val calls: List<PendingToolCall>,
    val assistantId: String?,
    val questionId: String?,
) {
    val summary: ChatToolRecoverySummary
        get() = ChatToolRecoverySummary(
            key = calls.first().recoveryKey,
            assistantId = assistantId,
            questionId = questionId,
            recordCount = calls.size,
            savedResults = calls.count { it.executionState == PendingToolCallStore.COMPLETED && it.result != null },
            unknownResults = calls.count { it.hasUnknownOutcome() },
            pendingInstall = calls.any { it.awaitsInstallApproval() },
            verifiedCallIds = calls.filter { !it.hasUnknownOutcome() && it.result != null }
                .mapTo(mutableSetOf()) { it.toolCallId },
            unhandledApproval = calls.count { it.awaitsInstallApproval() } > 1 ||
                calls.any { it.executionState == PendingToolCallStore.APPROVAL_PENDING && !it.awaitsInstallApproval() },
        )
}

internal fun PendingToolCall.awaitsInstallApproval(): Boolean =
    toolName == TOOL_MARKET_INSTALL && executionState == PendingToolCallStore.APPROVAL_PENDING &&
        pluginEntry != null && approvalDecision == null && !outcomeUnknown

internal fun PendingToolCall.hasUnknownOutcome(): Boolean = outcomeUnknown || when (executionState) {
    PendingToolCallStore.COMPLETED -> result == null
    PendingToolCallStore.APPROVAL_PENDING -> approvalDecision == PendingToolCallStore.APPROVAL_GRANTED
    PendingToolCallStore.ABORTED -> abortReason !in beforeExecutionStops
    else -> true
}

private val beforeExecutionStops = setOf(
    "user_denied", "policy_denied", "approval_timed_out", "approval_unresolved", "approval_cancelled",
    "budget_blocked", "hook_blocked", "channel_preflight_blocked", "user_answered",
)

private val terminalToolResults = setOf("SUCCESS", "DENIED", "BUDGET_BLOCKED")

internal fun UIMessage.isCompleteToolRecoveryReply(): Boolean =
    role == MessageRole.ASSISTANT && content.isNotBlank() && MessageMarkers.continuationPrefix(content) == null &&
        toolCallInfo == null && callReceipt == null && MessageMarkers.restartInterruption(reasoningReceiptJson) == null

internal suspend fun loadChatToolRecovery(
    repository: SessionRepository,
    sessionId: String,
    reconcile: Boolean,
): List<ChatToolRecoveryBatch> {
    return PendingToolCallStore.getForChat(sessionId).groupBy { it.recoveryKey }.entries.toList().asReversed().mapNotNull { (key, calls) ->
        val turn = key.turnId?.let { repository.getToolRecoveryTurn(sessionId, it) }
        val assistantIds = calls.mapNotNull { it.assistantMessageId }.toSet() + listOfNotNull(
            turn?.assistantMessageId?.takeIf(String::isNotBlank),
        )
        val questionIds = calls.mapNotNull { it.questionMessageId }.toSet() + listOfNotNull(
            turn?.inputUserMessageId?.takeIf(String::isNotBlank),
        )
        val assistantId = assistantIds.singleOrNull()
        val questionId = questionIds.singleOrNull()
        val committed = reconcile && assistantId != null &&
            repository.hasCompletedToolRecoveryReply(sessionId, assistantId, calls.last().createdAt) &&
            repository.getMessageAsUiMessage(sessionId, assistantId)?.isCompleteToolRecoveryReply() == true
        if (committed) {
            resultOf { PendingToolCallStore.clearRecovery(sessionId, key) }
                .onError { _, error -> Logger.w("ChatToolResume", "Could not remove committed reply recovery records", error) }
            return@mapNotNull null
        }
        val missingResults = calls.any { it.result == null && !it.awaitsInstallApproval() }
        val durable = if (turn != null && missingResults) {
            repository.getToolRecoveryReceipts(turn).associateBy { it.toolCallId }
        } else {
            emptyMap()
        }
        ChatToolRecoveryBatch(
            calls.map { call ->
                val row = durable[call.toolCallId]
                if (call.result == null && !call.awaitsInstallApproval() && row != null && row.toolName == call.toolName &&
                    row.finishedAt != null && row.finishedAt >= call.createdAt &&
                    row.status in terminalToolResults &&
                    row.resultJson != null
                ) {
                    call.copy(executionState = PendingToolCallStore.COMPLETED, result = row.resultJson.take(4_096))
                } else {
                    call
                }
            },
            assistantId,
            questionId,
        )
    }
}

internal suspend fun refreshChatToolRecovery(
    accessor: ChatStateAccessor,
    repository: SessionRepository,
    sessionId: String,
    isCurrent: () -> Boolean,
) {
    val batches = resultOf { loadChatToolRecovery(repository, sessionId, reconcile = !accessor.snapshot.isStreaming) }
        .onError { _, error -> Logger.w("ChatToolResume", "Could not read tool recovery records", error) }
        .getOrNull() ?: return
    val summaries = batches.map { it.summary }
    val recordCount = summaries.sumOf { it.recordCount }
    accessor.update { state ->
        if (!isCurrent() || state.isSwitchingSession || effectiveChatSessionId(state) != sessionId) {
            state
        } else {
            state.copy(
                streamState = state.streamState.copy(toolRecovery = summaries),
                pendingToolCallCount = recordCount,
            )
        }
    }
}
