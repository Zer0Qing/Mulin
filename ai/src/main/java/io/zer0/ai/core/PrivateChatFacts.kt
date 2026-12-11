package io.zer0.ai.core

import io.zer0.common.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withContext
import okhttp3.Request
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener

internal suspend fun ChatRequest.withPrivateFacts(): ChatRequest? {
    val facts = privateFacts?.invoke()?.takeIf { it.isNotBlank() } ?: return null
    val first = messages.firstOrNull()
    val withFacts = if (first?.role == MessageRole.SYSTEM) {
        listOf(first.copy(content = "${first.content}\n\n<device_context>\n$facts\n</device_context>")) + messages.drop(1)
    } else {
        listOf(UIMessage(role = MessageRole.SYSTEM, content = "<device_context>\n$facts\n</device_context>")) + messages
    }
    return copy(
        messages = withFacts,
        tools = null,
        toolChoice = null,
        nativeWebSearch = false,
        privateFacts = null,
        hasPrivateFacts = true,
        singleAttempt = true,
    )
}

internal fun EventSource.Factory.newChatEventSource(
    httpRequest: Request,
    chatRequest: ChatRequest,
    listener: EventSourceListener,
): EventSource = newEventSource(
    httpRequest,
    if (!chatRequest.hasPrivateFacts) listener else object : EventSourceListener() {
        override fun onOpen(eventSource: EventSource, response: Response) =
            Logger.withoutLogging { listener.onOpen(eventSource, response) }

        override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) =
            Logger.withoutLogging { listener.onEvent(eventSource, id, type, data) }

        override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) =
            Logger.withoutLogging { listener.onFailure(eventSource, t, response) }

        override fun onClosed(eventSource: EventSource) =
            Logger.withoutLogging { listener.onClosed(eventSource) }
    },
)

internal fun Provider.streamWithPrivateFacts(request: ChatRequest): Flow<ChatStreamEvent> = channelFlow {
    val privateRequest = request.withPrivateFacts()
    if (privateRequest == null) {
        streamChat(request.copy(privateFacts = null)).collect { send(it) }
    } else {
        withContext(Logger.mutedContext()) {
            try {
                streamChat(privateRequest).collect { event ->
                    when (event) {
                        is ChatStreamEvent.ToolCallDelta -> Unit
                        is ChatStreamEvent.Error -> send(ChatStreamEvent.Error(PRIVATE_REQUEST_ERROR))
                        is ChatStreamEvent.StreamInterrupted -> send(ChatStreamEvent.StreamInterrupted(PRIVATE_REQUEST_ERROR))
                        is ChatStreamEvent.ReasoningDelta -> Unit
                        else -> send(event)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                send(ChatStreamEvent.Error(PRIVATE_REQUEST_ERROR))
            }
        }
    }
}

internal suspend fun Provider.completeWithPrivateFacts(request: ChatRequest): ChatCompletion {
    val privateRequest = request.withPrivateFacts() ?: return completeText(request.copy(privateFacts = null))
    return withContext(Logger.mutedContext()) {
        try {
            completeText(privateRequest).copy(
                toolCalls = null,
                reasoningContent = null,
                thinkingSignature = null,
                thinkingEncryptedContent = null,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            throw IllegalStateException(PRIVATE_REQUEST_ERROR)
        }
    }
}

private const val PRIVATE_REQUEST_ERROR = "The private chat model request failed"
