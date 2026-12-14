package io.zer0.muse.data.plugin

import io.zer0.ai.core.ChatCompletion
import io.zer0.ai.core.ChatRequest
import io.zer0.ai.core.ChatRequestMode
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.HealthCheckResult
import io.zer0.ai.core.Model
import io.zer0.ai.core.Provider
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.UsageTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal typealias ToolPkgProviderCall = suspend (
    ProviderConfig,
    ToolPkgProviderMethod,
    String,
    ChatRequest?,
    Boolean,
    suspend (JsonElement) -> Unit,
) -> JsonElement

internal class ToolPkgProviderAdapter(
    private val config: ProviderConfig,
    private val call: ToolPkgProviderCall,
    private val failure: (ToolPkgProviderIssue) -> ToolPkgProviderFailure = { ToolPkgProviderFailure(it) },
) : Provider {
    override val id: String get() = config.id
    override val displayName: String get() = config.displayName

    override suspend fun listModels(config: ProviderConfig): List<Model> = translate {
        if (config.id != id || config.toolPkg != this.config.toolPkg) throw failure(ToolPkgProviderIssue.CONSENT)
        providerModels(call(config, ToolPkgProviderMethod.LIST, "", null, false) { }, id)
    }

    override suspend fun healthCheck(model: Model): HealthCheckResult = translate {
        val ok = providerConnectionSucceeded(call(config, ToolPkgProviderMethod.TEST, model.id, null, false) { })
        HealthCheckResult(ok, if (ok) null else failure(ToolPkgProviderIssue.CONNECTION).message)
    }

    suspend fun calculateInputTokens(request: ChatRequest): Int = translate {
        validateRequest(request)
        providerTokenEstimate(call(config, ToolPkgProviderMethod.ESTIMATE, request.model.id, request, false) { })
    }

    override fun streamChat(request: ChatRequest): Flow<ChatStreamEvent> = channelFlow {
        try {
            sendRequest(request, stream = true) { send(it) }
            send(ChatStreamEvent.Done("stop"))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (problem: ToolPkgProviderFailure) {
            send(ChatStreamEvent.Error(problem.message.orEmpty(), problem))
        }
    }.buffer(0)

    override suspend fun completeText(request: ChatRequest): ChatCompletion {
        val content = StringBuilder()
        var usage: UsageTokens? = null
        sendRequest(request, stream = false) { event ->
            when (event) {
                is ChatStreamEvent.ContentDelta -> content.append(event.delta)
                is ChatStreamEvent.UsageDelta -> usage = event.usage
                else -> Unit
            }
        }
        return ChatCompletion(text = content.toString(), finishReason = "stop", usageTokens = usage)
    }

    private suspend fun sendRequest(request: ChatRequest, stream: Boolean, emit: suspend (ChatStreamEvent) -> Unit): Unit = translate {
        validateRequest(request)
        val usage = ToolPkgProviderUsage()
        var chars = 0
        suspend fun consume(value: JsonElement, ignoreText: Boolean) {
            val fields = value as? JsonObject
            if (fields?.get("success") == JsonPrimitive(false)) throw failure(ToolPkgProviderIssue.CALLBACK)
            if (fields?.containsKey("toolCalls") == true || fields?.containsKey("tool_calls") == true) {
                throw failure(ToolPkgProviderIssue.UNSUPPORTED)
            }
            usage.update(value)?.let { emit(ChatStreamEvent.UsageDelta(it)) }
            if (fields?.containsKey("nonFatalError") == true) {
                emit(ChatStreamEvent.FallbackNotice(failure(ToolPkgProviderIssue.CONNECTION).message.orEmpty()))
            }
            if (ignoreText) return
            for (chunk in toolPkgChunks(value)) {
                if (chunk.length > 262_144 - chars) throw failure(ToolPkgProviderIssue.UNSUPPORTED)
                chars += chunk.length
                emit(ChatStreamEvent.ContentDelta(chunk))
            }
        }
        coroutineScope {
            val operation = async(start = CoroutineStart.LAZY) {
                val final = call(config, ToolPkgProviderMethod.SEND, request.model.id, request, stream) {
                    consume(it, ignoreText = false)
                }
                consume(final, ignoreText = chars > 0)
                if (chars == 0) throw failure(ToolPkgProviderIssue.CALLBACK)
            }
            val abort = request.abortSignal.addAbortListener { operation.cancel() }
            try {
                operation.await()
            } finally {
                abort.close()
            }
        }
    }

    private fun validateRequest(request: ChatRequest) {
        if (request.model.providerId != id || request.mode != ChatRequestMode.CHAT || request.nativeWebSearch ||
            request.toolChoice == "required" || request.messages.any {
                it.imageBase64List.isNotEmpty() || it.imageUrls.isNotEmpty() || it.attachments.isNotEmpty() ||
                    !it.toolCalls.isNullOrEmpty() || it.role == io.zer0.ai.core.MessageRole.TOOL
            }
        ) {
            throw failure(ToolPkgProviderIssue.UNSUPPORTED)
        }
    }

    private suspend fun <T> translate(action: suspend () -> T): T = try {
        action()
    } catch (problem: ToolPkgProviderFailure) {
        throw failure(problem.issue)
    }
}
