package io.zer0.ai.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.retryWhen
import kotlinx.serialization.Serializable
import javax.net.ssl.SSLException

@Serializable
data class ProviderRequestPolicy(
    val timeoutSeconds: Int? = null,
    val retryCount: Int? = null,
    val initialRetryDelaySeconds: Int = DEFAULT_INITIAL_RETRY_DELAY_SECONDS,
    val streamReplies: Boolean = true,
) {
    fun normalized(): ProviderRequestPolicy = copy(
        timeoutSeconds = timeoutSeconds?.coerceIn(MIN_TIMEOUT_SECONDS, MAX_TIMEOUT_SECONDS),
        retryCount = retryCount?.coerceIn(0, MAX_RETRIES),
        initialRetryDelaySeconds = initialRetryDelaySeconds.coerceIn(1, MAX_INITIAL_RETRY_DELAY_SECONDS),
    )

    companion object {
        const val MIN_TIMEOUT_SECONDS = 15
        const val MAX_TIMEOUT_SECONDS = 180
        const val DEFAULT_CUSTOM_TIMEOUT_SECONDS = 60
        const val MAX_RETRIES = 5
        const val DEFAULT_INITIAL_RETRY_DELAY_SECONDS = 1
        const val MAX_INITIAL_RETRY_DELAY_SECONDS = 10
    }
}

/** Preserves the provider failure while recording that a buffered stream produced output. */
class ProviderPartialResponseException(
    error: ProviderError,
) : ProviderException(error)

private val providerToolPayloadKeys = setOf("tools", "functions", "web_search_options")

fun ProviderConfig.mayExecuteCustomTools(): Boolean = when (val options = resolvedSpecific()) {
    is ProviderSpecificConfig.OpenAI -> options.customBody.keys.any(providerToolPayloadKeys::contains)
    is ProviderSpecificConfig.Custom -> options.requestTemplate.isNotBlank() ||
        options.customBody.keys.any(providerToolPayloadKeys::contains)
    is ProviderSpecificConfig.Anthropic, is ProviderSpecificConfig.Gemini -> false
}

internal fun List<UIMessage>.hasCurrentToolResult(): Boolean =
    asReversed().asSequence().takeWhile { it.role != MessageRole.USER }.any { it.role == MessageRole.TOOL }

internal fun ChatRequest.allowsProviderPolicyReplay(): Boolean =
    !singleAttempt && !nativeWebSearch && privateFacts == null && !messages.hasCurrentToolResult()

internal fun ProviderRequestPolicy.retryDelayMillis(failure: Throwable, attempt: Long): Long? {
    if (failure is CancellationException || failure is ProviderPartialResponseException ||
        attempt >= (retryCount ?: 0)
    ) return null

    val error = (failure as? ProviderException)?.providerError ?: ProviderError.from(failure)
    val backoff = ((initialRetryDelaySeconds * 1_000L) shl attempt.toInt()).coerceAtMost(30_000L)
    return when (error) {
        is ProviderError.RateLimit -> error.interactiveDelayMillis(backoff)?.let { maxOf(backoff, it) }
        is ProviderError.Network -> backoff.takeUnless { error.cause is SSLException }
        is ProviderError.ServerError -> backoff
        is ProviderError.Unknown -> backoff.takeIf { error.httpCode == 408 }
        is ProviderError.AuthError,
        is ProviderError.InvalidRequest,
        is ProviderError.Cancelled,
        is ProviderError.InsufficientQuota,
        -> null
    }
}

internal suspend fun ProviderRequestPolicy.completeWithRetry(
    request: ChatRequest,
    beforeRetry: suspend () -> Unit,
    dispatch: suspend (ChatRequest) -> ChatCompletion,
): ChatCompletion {
    if (retryCount == null || !request.allowsProviderPolicyReplay()) return dispatch(request)

    val singleRequest = request.copy(singleAttempt = true)
    var attempt = 0L
    while (true) {
        currentCoroutineContext().ensureActive()
        if (request.abortSignal.aborted) throw CancellationException("Provider request cancelled")
        try {
            return dispatch(singleRequest)
        } catch (failure: Exception) {
            val wait = retryDelayMillis(failure, attempt) ?: throw failure
            attempt++
            delay(wait)
            if (request.abortSignal.aborted) throw CancellationException("Provider request cancelled")
            beforeRetry()
        }
    }
}

internal fun ProviderRequestPolicy.streamWithRetry(
    request: ChatRequest,
    beforeRetry: suspend () -> Unit,
    dispatch: (ChatRequest) -> Flow<ChatStreamEvent>,
): Flow<ChatStreamEvent> {
    if (retryCount == null || !request.allowsProviderPolicyReplay()) return dispatch(request)

    val singleRequest = request.copy(singleAttempt = true)
    return flow {
        if (request.abortSignal.aborted) throw CancellationException("Provider request cancelled")
        var forwarded = false
        dispatch(singleRequest).collect { event ->
            if (!forwarded && event is ChatStreamEvent.Error && event.throwable != null) {
                throw InitialStreamFailure(event)
            }
            forwarded = true
            emit(event)
        }
    }.retryWhen { failure, attempt ->
        val error = (failure as? InitialStreamFailure)?.event?.throwable ?: return@retryWhen false
        val wait = retryDelayMillis(error, attempt) ?: return@retryWhen false
        delay(wait)
        if (request.abortSignal.aborted) return@retryWhen false
        beforeRetry()
        true
    }.catch { failure ->
        when (failure) {
            is InitialStreamFailure -> emit(failure.event)
            is ProviderException -> emit(ChatStreamEvent.Error(failure.message.orEmpty(), failure))
            else -> throw failure
        }
    }
}

private class InitialStreamFailure(val event: ChatStreamEvent.Error) : RuntimeException(event.throwable)
