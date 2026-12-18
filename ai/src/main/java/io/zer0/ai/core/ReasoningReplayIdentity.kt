package io.zer0.ai.core

import io.zer0.ai.openai.normalizeDeepSeekModelId
import io.zer0.ai.openai.outgoingModelId
import kotlinx.serialization.Serializable

@Serializable
data class ReasoningReplayIdentity(
    val providerId: String,
    val protocol: ProviderType,
    val wireModelId: String,
)

fun ProviderConfig.reasoningReplayIdentity(modelId: String, protocol: ProviderType? = null): ReasoningReplayIdentity {
    val openAi = resolvedSpecific() as? ProviderSpecificConfig.OpenAI
    val effectiveProtocol = protocol ?: if (openAi?.useResponseApi == true) ProviderType.OPENAI_RESPONSES else type
    val wireModelId = if (effectiveProtocol == ProviderType.OPENAI || effectiveProtocol == ProviderType.OPENAI_RESPONSES) {
        normalizeDeepSeekModelId(outgoingModelId(modelId, openAi?.stripModelPrefix.orEmpty()), resolvedBaseUrl())
    } else {
        modelId
    }
    return ReasoningReplayIdentity(id, effectiveProtocol, wireModelId)
}
