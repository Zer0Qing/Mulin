package io.zer0.muse.data.groupchat

import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.muse.data.assistant.AssistantEntity

internal data class GroupChatModelRoute(val model: Model, val provider: ProviderConfig)

internal fun ProviderConfig.groupChatModels(): List<Model> =
    if (enabled) models.filter { "text" in it.inputModalities && "text" in it.outputModalities } else emptyList()

internal fun resolveGroupChatModel(
    assistant: AssistantEntity?,
    providers: List<ProviderConfig>,
    activeProviderId: String?,
    selectedModelId: String?,
    strictDefault: Boolean = false,
): GroupChatModelRoute? {
    val providerId = assistant?.providerId?.takeIf(String::isNotBlank)
    val modelId = assistant?.modelId?.takeIf(String::isNotBlank)
    val activeProvider = providers.firstOrNull { it.id == activeProviderId && it.enabled }
    if (providerId != null) {
        val provider = providers.firstOrNull { it.id == providerId } ?: return null
        val models = provider.groupChatModels()
        val model = if (modelId == null) models.firstOrNull() else models.firstOrNull { it.id == modelId }
        return model?.let { GroupChatModelRoute(it, provider) }
    }

    if (modelId != null) {
        // 存量绑定可能仅保存了模型编号。同名时优先使用当前全局供应商。
        activeProvider?.let { provider ->
            provider.groupChatModels().firstOrNull { it.id == modelId }?.let { return GroupChatModelRoute(it, provider) }
        }
        return providers.firstNotNullOfOrNull { provider ->
            provider.groupChatModels().firstOrNull { it.id == modelId }?.let { GroupChatModelRoute(it, provider) }
        }
    }

    if (strictDefault) {
        val provider = activeProvider ?: return null
        val model = provider.groupChatModels().firstOrNull { it.id == selectedModelId } ?: return null
        return GroupChatModelRoute(model, provider)
    }
    val provider = activeProvider?.takeIf { it.groupChatModels().isNotEmpty() }
        ?: providers.firstOrNull { it.groupChatModels().isNotEmpty() }
        ?: return null
    val models = provider.groupChatModels()
    val selected = models.firstOrNull { it.id == selectedModelId } ?: models.first()
    return GroupChatModelRoute(selected, provider)
}
