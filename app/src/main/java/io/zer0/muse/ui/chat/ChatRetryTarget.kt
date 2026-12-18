package io.zer0.muse.ui.chat

import kotlin.uuid.Uuid

internal class ChatCheckpointWriteFailure(cause: Throwable) : IllegalStateException("Could not save the reply checkpoint", cause)

data class ChatRetryTarget internal constructor(
    val sessionId: String,
    val questionId: Uuid,
    val editedReplyId: Uuid? = null,
    val pendingSendId: String? = null,
    val failedReplyId: Uuid? = null,
    val failedReplyStartedAt: Long? = null,
    internal val submittedRoute: SubmittedChatRoute? = null,
    internal val configuredModelId: String? = null,
    internal val configuredProviderId: String? = null,
    internal val unansweredRateLimit: Boolean = false,
)

internal fun ChatError.availableRetry(state: ChatUiState, latestQuestion: Uuid?): ChatRetryTarget? {
    val target = retryTarget ?: return null
    val eligible = type.permitsManualChatRetry() || (type == ChatErrorType.RateLimit && target.unansweredRateLimit)
    if (!isRecoverable || !eligible ||
        state.isStreaming || state.isSwitchingSession || effectiveChatSessionId(state) != target.sessionId
    ) {
        return null
    }
    // An edited question may precede later turns. Only its own pending reply can be resumed.
    val expected = if (target.editedReplyId == null) latestQuestion else state.streamState.failedEditedQuestionId
    return target.takeIf { it.questionId == expected }
}

internal fun ChatError.availableBannerRetry(state: ChatUiState, latestQuestion: Uuid?): ChatRetryTarget? =
    availableRetry(state, latestQuestion)?.takeUnless { retry ->
        state.streamState.toolRecovery.any {
            it.blocksReplyAction(retry.failedReplyId?.toString(), retry.questionId.toString())
        }
    }

internal fun ChatErrorType.permitsManualChatRetry(): Boolean = when (this) {
    ChatErrorType.NETWORK, ChatErrorType.UNKNOWN -> true
    ChatErrorType.API_KEY, ChatErrorType.RateLimit, ChatErrorType.MODEL_ERROR,
    ChatErrorType.TOOL_ERROR, ChatErrorType.MCP_UNAVAILABLE,
    -> false
}
