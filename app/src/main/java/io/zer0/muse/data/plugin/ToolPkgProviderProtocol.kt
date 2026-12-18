package io.zer0.muse.data.plugin

import io.zer0.ai.core.ChatRequest
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ReasoningLevel
import io.zer0.ai.core.UsageTokens
import io.zer0.common.AppJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal enum class ToolPkgProviderMethod {
    LIST, TEST, ESTIMATE, SEND;

    val wireName: String get() = when (this) {
        LIST -> "listModels"
        TEST -> "testConnection"
        ESTIMATE -> "calculateInputTokens"
        SEND -> "sendMessage"
    }
}

internal enum class ToolPkgProviderIssue {
    UNAVAILABLE, CONSENT, SOURCE, UNSUPPORTED, ENDPOINT, CONNECTION, CALLBACK, EMPTY, RUNTIME
}

internal class ToolPkgProviderFailure(val issue: ToolPkgProviderIssue, message: String = issue.name) :
    IllegalStateException(message)

internal fun providerEvent(
    config: ProviderConfig,
    key: String,
    method: ToolPkgProviderMethod,
    executionId: String,
    modelId: String = "",
    request: ChatRequest? = null,
    stream: Boolean = false,
): JsonObject = buildJsonObject {
    val ref = requireNotNull(config.toolPkg)
    val shareTools = ref.shareTools && request?.toolChoice != "none"
    put("chatId", executionId)
    put("config", buildJsonObject {
        put("id", config.id)
        put("name", config.displayName)
        put("apiKey", key)
        put("apiEndpoint", ref.endpoint)
        put("modelName", modelId)
        put("customHeaders", JsonObject(emptyMap()))
        put("customParameters", JsonArray(emptyList()))
        for (flag in listOf("enableDirectImageProcessing", "enableDirectAudioProcessing", "enableDirectVideoProcessing",
            "enableGoogleSearch", "enableClaude1hPromptCache")) put(flag, false)
        put("enableToolCall", shareTools)
        put("requestLimitPerMinute", config.requestLimitPerMinute)
        put("maxConcurrentRequests", config.maxConcurrentRequests)
    })
    if (request != null) {
        put("chatHistory", buildJsonArray {
            for (message in request.messages) {
                add(buildJsonObject {
                    put("kind", when (message.role) {
                        MessageRole.USER -> "USER"
                        MessageRole.SYSTEM -> "SYSTEM"
                        MessageRole.ASSISTANT -> "ASSISTANT"
                        MessageRole.TOOL -> "TOOL_RESULT"
                    })
                    put("content", message.content)
                })
            }
        })
        if (shareTools && !request.tools.isNullOrEmpty()) {
            put("availableTools", buildJsonArray {
                request.tools.orEmpty().forEach { tool ->
                    add(buildJsonObject {
                        put("name", tool.name)
                        put("description", tool.description)
                        put("parameters", tool.parametersJsonSchema)
                        put("parametersStructured", AppJson.parseToJsonElement(tool.parametersJsonSchema))
                    })
                }
            })
        }
        if (method == ToolPkgProviderMethod.SEND) {
            put("modelParameters", buildJsonArray {
                fun parameter(name: String, type: String, value: JsonPrimitive) {
                    add(buildJsonObject {
                        put("id", name)
                        put("name", name)
                        put("value", value)
                        put("type", type)
                        put("category", "SAMPLING")
                        put("enabled", true)
                        put("custom", false)
                    })
                }
                request.temperature?.let { parameter("temperature", "FLOAT", JsonPrimitive(it)) }
                request.topP?.let { parameter("top_p", "FLOAT", JsonPrimitive(it)) }
                request.maxTokens?.let { parameter("max_tokens", "INT", JsonPrimitive(it)) }
            })
            put("enableThinking", request.reasoningLevel !in setOf(ReasoningLevel.OFF, ReasoningLevel.AUTO))
            put("stream", stream)
            put("preserveThinkInHistory", false)
            put("enableRetry", false)
        }
    }
}

internal fun providerModels(value: JsonElement, providerId: String): List<Model> {
    val items = ((value as? JsonObject)?.get("models") ?: value) as? JsonArray
        ?: throw ToolPkgProviderFailure(ToolPkgProviderIssue.UNSUPPORTED)
    return items.asSequence().mapNotNull { entry ->
        val fields = entry as? JsonObject
        val id = (fields?.string("id") ?: fields?.string("model") ?: fields?.string("name")
            ?: (entry as? JsonPrimitive)?.takeIf { it.isString }?.content)
            ?.trim()?.takeIf { it.length in 1..256 && it.none(Char::isISOControl) } ?: return@mapNotNull null
        val name = (fields?.string("name") ?: fields?.string("displayName") ?: fields?.string("title"))
            ?.take(160)?.filterNot(Char::isISOControl)?.ifBlank { id } ?: id
        Model(id = id, name = name, providerId = providerId, userEdited = true)
    }.distinctBy(Model::id).take(200).toList()
}

internal fun providerConnectionSucceeded(value: JsonElement): Boolean = when (value) {
    is JsonObject -> value["success"] == null || value["success"] == JsonPrimitive(true)
    is JsonPrimitive -> value.isString || value == JsonPrimitive(true)
    else -> false
}

internal fun providerTokenEstimate(value: JsonElement): Int =
    (if (value is JsonObject) value["tokens"] ?: value["inputTokens"] ?: value["count"] else value)
        .nonNegativeInteger() ?: throw ToolPkgProviderFailure(ToolPkgProviderIssue.UNSUPPORTED)

internal class ToolPkgProviderUsage {
    private data class Counts(val input: Int?, val cached: Int?, val output: Int?) {
        fun merge(previous: Counts?) = Counts(
            input ?: previous?.input,
            cached ?: previous?.cached,
            output ?: previous?.output,
        )
    }

    private val attempts = mutableMapOf<Int, Counts>()

    fun update(value: JsonElement): UsageTokens? {
        val obj = value as? JsonObject ?: return null
        val fields = obj["usage"] as? JsonObject ?: obj
        val counts = Counts(fields.token("input", "inputTokens"), fields.token("cachedInput", "cachedInputTokens"),
            fields.token("output", "outputTokens"))
        if (counts == Counts(null, null, null)) return null
        val attempt = (fields.token("attempt", "attemptNumber") ?: obj.token("attempt", "attemptNumber"))
            ?.coerceAtLeast(1)
        if (attempt == null) attempts.clear()
        val index = attempt ?: 1
        val merged = counts.merge(attempts[index])
        if (attempts.size >= 128 && index !in attempts) throw ToolPkgProviderFailure(ToolPkgProviderIssue.UNSUPPORTED)
        attempts[index] = merged
        fun total(field: (Counts) -> Int?): Int = attempts.values.sumOf { field(it)?.toLong() ?: 0L }
            .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        return UsageTokens(
            promptTokens = total(Counts::input),
            completionTokens = total(Counts::output),
            cachedTokens = total(Counts::cached),
        )
    }

    private fun JsonObject.token(primary: String, alias: String): Int? =
        get(primary).nonNegativeInteger() ?: get(alias).nonNegativeInteger()
}

private fun JsonElement?.nonNegativeInteger(): Int? {
    val value = (this as? JsonPrimitive)?.content?.takeIf { it.length <= 40 }?.toBigDecimalOrNull()
        ?: return null
    if (value.signum() < 0 || value > Int.MAX_VALUE.toBigDecimal() || value.stripTrailingZeros().scale() > 0) return null
    return value.toInt()
}
