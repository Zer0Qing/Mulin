package io.zer0.ai.core

import io.zer0.ai.registry.ModelRegistry
import io.zer0.common.AppJson
import io.zer0.common.Logger
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

enum class ReasoningControl(val levels: Set<ReasoningLevel>) {
    UNAVAILABLE(emptySet()),
    SWITCH(emptySet()),
    EFFORT(setOf(ReasoningLevel.LOW, ReasoningLevel.MEDIUM, ReasoningLevel.HIGH)),
    BUDGET(setOf(ReasoningLevel.LOW, ReasoningLevel.MEDIUM, ReasoningLevel.HIGH, ReasoningLevel.XHIGH));

    fun requestLevel(requested: ReasoningLevel): ReasoningLevel = when (this) {
        UNAVAILABLE -> ReasoningLevel.OFF
        SWITCH -> if (requested == ReasoningLevel.OFF) ReasoningLevel.OFF else ReasoningLevel.AUTO
        EFFORT -> if (requested == ReasoningLevel.XHIGH) ReasoningLevel.HIGH else requested
        BUDGET -> requested
    }
}

fun ProviderConfig.reasoningControl(model: Model): ReasoningControl {
    val enhanced = ModelRegistry.enhanceForProvider(model, this)
    if (!enhanced.allowsReasoning(protocolDefault = enhanced.supportsReasoning())) return ReasoningControl.UNAVAILABLE
    val route = reasoningReplayIdentity(model.id)
    return when (route.protocol) {
        ProviderType.ANTHROPIC -> ReasoningControl.BUDGET
        ProviderType.GEMINI -> if (usesGeminiThinkingLevel(model.id)) ReasoningControl.EFFORT else ReasoningControl.BUDGET
        ProviderType.OPENAI_RESPONSES -> ReasoningControl.EFFORT
        ProviderType.OPENAI -> {
            val compat = resolvedCompat(model.id)
            when (compat.thinkingFormat) {
                ThinkingFormat.QWEN -> ReasoningControl.BUDGET
                ThinkingFormat.OPENROUTER -> ReasoningControl.EFFORT
                ThinkingFormat.QWEN_CHAT_TEMPLATE, ThinkingFormat.ZHIPU, ThinkingFormat.KIMI,
                ThinkingFormat.VOLCENGINE, ThinkingFormat.LONGCAT -> ReasoningControl.SWITCH
                ThinkingFormat.ANTHROPIC, ThinkingFormat.DEEPSEEK -> ReasoningControl.UNAVAILABLE
                null -> if (compat.supportsReasoningEffort) ReasoningControl.EFFORT else ReasoningControl.UNAVAILABLE
            }
        }
    }
}

internal fun usesGeminiThinkingLevel(modelId: String?): Boolean {
    val id = modelId?.lowercase() ?: return false
    return !id.contains("gemini-1") && !id.contains("gemini-2")
}

@Serializable
data class AcceptedModelRequest(
    val providerId: String,
    val modelId: String,
    val protocol: ProviderType,
    val reasoningParameters: Map<String, String>,
)

class AcceptedModelRequestObserver(
    internal val onAccepted: (AcceptedModelRequest) -> Unit,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<AcceptedModelRequestObserver>
}

internal fun ChatRequest.reportAcceptedModelRequest(config: ProviderConfig, protocol: ProviderType, body: String) {
    if (acceptedRequestObserver == null) return
    val payload = try {
        AppJson.parseToJsonElement(body) as? JsonObject
    } catch (error: SerializationException) {
        Logger.w("ModelRequest", "Could not decode accepted model request metadata", error)
        return
    } ?: return
    reportAcceptedModelRequest(config, protocol, payload)
}

internal fun ChatRequest.reportAcceptedModelRequest(config: ProviderConfig, protocol: ProviderType, payload: JsonObject) {
    val observer = acceptedRequestObserver ?: return
    val parameters = buildMap {
        fun read(path: String, parent: JsonObject?, key: String) {
            val value = (parent?.get(key) as? JsonPrimitive)?.contentOrNull ?: return
            if (value in REASONING_CONTROL_VALUES || value.toIntOrNull() != null) put(path, value)
        }
        fun JsonObject?.child(key: String) = this?.get(key) as? JsonObject

        when (protocol) {
            ProviderType.OPENAI -> {
                read("reasoning_effort", payload, "reasoning_effort")
                read("reasoning.effort", payload.child("reasoning"), "effort")
                read("thinking.type", payload.child("thinking"), "type")
                read("thinking.budget_tokens", payload.child("thinking"), "budget_tokens")
                read("enable_thinking", payload, "enable_thinking")
                read("thinking_budget", payload, "thinking_budget")
                read("chat_template_kwargs.enable_thinking", payload.child("chat_template_kwargs"), "enable_thinking")
            }
            ProviderType.OPENAI_RESPONSES -> read("reasoning.effort", payload.child("reasoning"), "effort")
            ProviderType.ANTHROPIC -> {
                read("thinking.type", payload.child("thinking"), "type")
                read("thinking.budget_tokens", payload.child("thinking"), "budget_tokens")
            }
            ProviderType.GEMINI -> {
                val thinking = payload.child("generationConfig").child("thinkingConfig")
                read("thinkingConfig.thinkingBudget", thinking, "thinkingBudget")
                read("thinkingConfig.thinkingLevel", thinking, "thinkingLevel")
            }
        }
    }
    val wireModel = (payload["model"] as? JsonPrimitive)?.contentOrNull
        ?: config.reasoningReplayIdentity(model.id, protocol).wireModelId
    observer.onAccepted(AcceptedModelRequest(config.id, wireModel, protocol, parameters))
}

private val REASONING_CONTROL_VALUES = setOf(
    "none", "off", "false", "true", "disabled", "enabled", "adaptive",
    "minimal", "low", "medium", "high", "xhigh", "max",
)
