package io.zer0.muse.data.provider

import io.zer0.ai.core.ChatStopReason
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.muse.transformer.stripThinkTags
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow

internal sealed interface ProviderStreamProbeResult {
    data object Verified : ProviderStreamProbeResult
    data object Unconfirmed : ProviderStreamProbeResult
    data class Failed(val reason: ProviderProbeFailure) : ProviderStreamProbeResult
}

internal suspend fun Flow<ChatStreamEvent>.checkStreamCompletion(
    resolveFailure: (String, Throwable?) -> ProviderProbeFailure,
): ProviderStreamProbeResult {
    val text = StringBuilder()
    var confirmed = false
    var unexpected = false
    var failure: ProviderProbeFailure? = null
    collect { event ->
        currentCoroutineContext().ensureActive()
        when (event) {
            is ChatStreamEvent.ContentDelta -> if (!confirmed) text.append(event.delta) else Unit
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
    currentCoroutineContext().ensureActive()
    val visibleText = stripThinkTags(text.toString()).isNotBlank()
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
