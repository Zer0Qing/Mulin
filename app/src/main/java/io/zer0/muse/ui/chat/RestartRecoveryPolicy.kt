package io.zer0.muse.ui.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.chat.ToolRecoveryKey
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.chat.delegationReceiptAnchor
import io.zer0.muse.data.session.MessageMarkers

private val continueCommands = setOf(
    "继续", "请继续", "繼續", "請繼續", "continue", "please continue",
    "続けて", "続けてください", "계속", "계속해 주세요", "계속해주세요",
    "продолжай", "пожалуйста, продолжай", "continúa", "por favor, continúa",
    "continue, por favor", "continuer", "bitte weiter",
)

internal fun isRestartContinueCommand(text: String): Boolean =
    text.trim().trimEnd { it in ".!?。！？…．" }.trimEnd().lowercase() in continueCommands

internal data class RestartRecoveryTarget(
    val reply: UIMessage,
    val questionId: String,
    val interruption: MessageMarkers.RestartInterruption,
)

internal fun restartRecoveryTarget(messages: List<UIMessage>, preferences: ChatPreferences = ChatPreferences()): RestartRecoveryTarget? {
    val question = messages.indexOfLast { it.role == MessageRole.USER }
    if (question < 0) return null
    val input = messages[question]
    val questionId = input.id.toString()
    val replies = messages.subList(question + 1, messages.size).filter {
        it.role == MessageRole.ASSISTANT && it.toolCallInfo == null && it.callReceipt == null &&
            it.delegationReceiptAnchor == null && it.toolCalls.isNullOrEmpty()
    }
    val reply = latestActionableAssistantReply(replies, preferences) ?: return null
    val interruption = MessageMarkers.restartInterruption(reply.reasoningReceiptJson) ?: return null
    if (interruption.questionId != null && interruption.questionId != questionId) return null
    if (reply.parentGroupId != questionId && (interruption.questionId != questionId ||
            input.variantGroupId == null || reply.parentGroupId != input.variantGroupId)
    ) return null
    return RestartRecoveryTarget(reply, questionId, interruption)
}

internal sealed interface RestartRecoveryDecision {
    data class Continue(val key: ToolRecoveryKey?) : RestartRecoveryDecision
    data object VerifyResult : RestartRecoveryDecision
    data object NeedsApproval : RestartRecoveryDecision
    data object MissingScope : RestartRecoveryDecision
}

internal fun RestartRecoveryTarget.recoveryDecision(summaries: List<ChatToolRecoverySummary>): RestartRecoveryDecision {
    val replyId = reply.id.toString()
    val generationId = interruption.generationId?.takeIf(String::isNotBlank)
    if (summaries.any { it.questionId == questionId && it.unknownResults > 0 }) {
        return RestartRecoveryDecision.VerifyResult
    }
    val relevant = summaries.filter {
        (generationId != null && it.key.generationId == generationId) ||
            it.assistantId == replyId || it.assistantId == null && (it.questionId == questionId || it.questionId == null)
    }
    val exact = relevant.singleOrNull()
    if (relevant.isNotEmpty() &&
        (exact == null || generationId == null || exact.key.generationId != generationId ||
            exact.assistantId != replyId || exact.questionId != questionId || exact.unknownResults > 0)
    ) return RestartRecoveryDecision.VerifyResult
    val pendingCall = interruption.pendingCallId?.takeIf(String::isNotBlank)
    if (interruption.uncertainTool && (pendingCall == null || pendingCall !in exact?.verifiedCallIds.orEmpty())) {
        return RestartRecoveryDecision.VerifyResult
    }
    if (exact?.unhandledApproval == true) return RestartRecoveryDecision.NeedsApproval
    if (interruption.spaceId.isNullOrBlank() || interruption.assistantId.isNullOrBlank() ||
        interruption.questionId.isNullOrBlank()
    ) {
        return RestartRecoveryDecision.MissingScope
    }
    return RestartRecoveryDecision.Continue(exact?.key)
}

internal fun restartRecoveryNote(
    state: ChatUiState,
    target: RestartRecoveryTarget?,
    message: UIMessage,
    visibleSpace: String?,
): Int? {
    if (state.isSwitchingSession || state.isStreaming || target == null || target.reply.id != message.id) return null
    if (visibleSpace == null || target.interruption.spaceId?.let { it != visibleSpace } == true) return null
    if (target.interruption.assistantId?.let { it != (state.currentAssistant?.id ?: "default") } == true) return null
    val sessionId = effectiveChatSessionId(state) ?: return null
    if (state.pendingToolApprovals.any { it.sessionId == sessionId }) return null
    return when (target.recoveryDecision(state.streamState.toolRecovery)) {
        is RestartRecoveryDecision.Continue -> R.string.chat_restart_continue
        RestartRecoveryDecision.VerifyResult -> R.string.chat_restart_verify_result
        RestartRecoveryDecision.NeedsApproval -> R.string.chat_restart_needs_approval
        RestartRecoveryDecision.MissingScope -> null
    }
}
