package io.zer0.muse.data.provider

import io.zer0.ai.core.ChatStopReason
import io.zer0.ai.core.ChatStreamEvent
import kotlinx.coroutines.flow.Flow

internal sealed interface ProviderStreamProbeResult {
    data object Verified : ProviderStreamProbeResult
    data object Unconfirmed : ProviderStreamProbeResult
    data class Failed(val reason: ProviderProbeFailure) : ProviderStreamProbeResult
}

internal suspend fun Flow<ChatStreamEvent>.checkStreamCompletion(
    resolveFailure: (String, Throwable?) -> ProviderProbeFailure,
): ProviderStreamProbeResult {
    var visibleText = false
    var confirmed = false
    var unexpected = false
    var failure: ProviderProbeFailure? = null
    collect { event ->
        when (event) {
            is ChatStreamEvent.ContentDelta -> visibleText = visibleText || event.delta.isNotBlank()
            is ChatStreamEvent.Done -> {
                if (confirmed || !ChatStopReason.isNormalCompletion(event.finishReason)) unexpected = true
                confirmed = ChatStopReason.isNormalCompletion(event.finishReason)
            }
            is ChatStreamEvent.Error -> failure = resolveFailure(event.message, event.throwable)
            is ChatStreamEvent.StreamInterrupted -> failure = resolveFailure(event.message, event.throwable)
            is ChatStreamEvent.FallbackNotice, is ChatStreamEvent.ToolCallDelta, is ChatStreamEvent.ImageDelta ->
                unexpected = true
            is ChatStreamEvent.ReasoningDelta, is ChatStreamEvent.UsageDelta, is ChatStreamEvent.CitationDelta -> Unit
        }
    }
    return when {
        failure != null && failure != ProviderProbeFailure.OTHER -> ProviderStreamProbeResult.Failed(checkNotNull(failure))
        unexpected || !confirmed || failure != null -> if (visibleText) {
            ProviderStreamProbeResult.Unconfirmed
        } else {
            ProviderStreamProbeResult.Failed(failure ?: ProviderProbeFailure.NO_VISIBLE_REPLY)
        }
        !visibleText -> ProviderStreamProbeResult.Failed(ProviderProbeFailure.NO_VISIBLE_REPLY)
        else -> ProviderStreamProbeResult.Verified
    }
}
