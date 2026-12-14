package io.zer0.muse.tools

import io.zer0.ai.core.ChatCompletion
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderSpecificConfig
import io.zer0.ai.core.isToolPkgProvider
import io.zer0.common.Hashing
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.groupchat.GroupChatModelRoute
import io.zer0.muse.data.groupchat.resolveGroupChatModel
import kotlinx.coroutines.flow.first

internal fun botGoalReviewRouteKey(assistantId: String, provider: ProviderConfig, modelId: String): String {
    val endpoint = when (val config = provider.resolvedSpecific()) {
        is ProviderSpecificConfig.Custom -> listOf(config.chatCompletionsPath, config.responsePath)
        is ProviderSpecificConfig.OpenAI -> listOf(
            config.chatCompletionsPath,
            config.useResponseApi.toString(),
            config.responsesPath,
            config.stripModelPrefix,
        )
        else -> emptyList()
    }
    val identity = listOf(assistantId, provider.id, provider.type.name, provider.baseUrl, modelId) + endpoint
    return Hashing.sha256Hex(identity.joinToString("") { "${it.length}:$it" })
}

internal suspend fun resolveBotGoalModelRoute(assistant: AssistantEntity, settings: SettingsRepository): GroupChatModelRoute? {
    val active = settings.activeProviderIdFlow.first()
    val providers = settings.providersFlow.first()
    val selected = settings.selectedModelIdFlow.first()
    val storedModel = assistant.modelId?.takeIf(String::isNotBlank)
    if (assistant.providerId.isNullOrBlank() && storedModel != null) {
        val compatible = providers.filter { it.enabled && it.models.any { model -> model.id == storedModel } }
        if (compatible.none { it.id == active } && compatible.size != 1) return null
    }
    val route = resolveGroupChatModel(assistant, providers, active, selected, strictDefault = true) ?: return null
    if (route.provider.isToolPkgProvider) return null
    val overridesSafe = when (val specific = route.provider.specific) {
        is ProviderSpecificConfig.Custom -> specific.requestTemplate.isBlank() && specific.customBody.isEmpty()
        is ProviderSpecificConfig.OpenAI -> specific.customBody.isEmpty()
        else -> true
    }
    return route.takeIf { overridesSafe }
}

internal fun ChatCompletion.isGoalComplete(): Boolean {
    val reason = finishReason
    return toolCalls.isNullOrEmpty() && fallbackNotice == null &&
        (reason == null || reason.lowercase() in setOf("stop", "end_turn", "stop_sequence", "completed"))
}
