package io.zer0.muse.ui.agentbot

import io.zer0.ai.core.FreeModelConfig
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelReference
import io.zer0.ai.core.ProviderConfig
import io.zer0.muse.data.agentbot.AgentModelRouter
import io.zer0.muse.data.assistant.AssistantEntity

internal sealed interface AgentForegroundAvailability {
    data object Checking : AgentForegroundAvailability
    data object ReadFailed : AgentForegroundAvailability
    data class Ready(val builtInFree: Boolean) : AgentForegroundAvailability
    data class NeedsSetup(val issue: AgentModelRouter.RouteIssue? = null) : AgentForegroundAvailability
}

internal data class AgentForegroundStatus(
    val availability: AgentForegroundAvailability = AgentForegroundAvailability.Checking,
    val modelLabel: String = "",
    val reasoning: io.zer0.muse.data.ReasoningDecision? = null,
)

internal fun foregroundAvailability(provider: ProviderConfig?, model: Model?): AgentForegroundAvailability {
    if (provider == null) return AgentForegroundAvailability.NeedsSetup()
    if (model == null) return AgentForegroundAvailability.NeedsSetup(AgentModelRouter.RouteIssue.MODEL_MISSING)
    val role = AgentModelRouter.Role.FOREGROUND
    val route = AgentModelRouter.inspect(role, AgentModelRouter.Binding(provider.id, model.id), listOf(provider))
    return when (route) {
        is AgentModelRouter.Route.Selected -> {
            val freeProvider = FreeModelConfig.isFreeProvider(
                provider.id,
                provider.resolvedBaseUrl(),
                provider.apiKey,
                provider.hiddenFromSettings,
            )
            val usingFreeCredential = freeProvider && FreeModelConfig.resolveApiKey(
                provider.id, provider.resolvedBaseUrl(), model.id, provider.apiKey, provider.hiddenFromSettings,
            ) != null
            if (freeProvider && !usingFreeCredential) {
                AgentForegroundAvailability.NeedsSetup(AgentModelRouter.RouteIssue.CREDENTIALS_MISSING)
            } else {
                AgentForegroundAvailability.Ready(usingFreeCredential)
            }
        }
        is AgentModelRouter.Route.Unavailable -> AgentForegroundAvailability.NeedsSetup(route.issue)
        AgentModelRouter.Route.Inherited -> AgentForegroundAvailability.NeedsSetup(AgentModelRouter.RouteIssue.MODEL_MISSING)
    }
}

internal data class AgentForegroundPickerOrigin(
    val assistantId: String,
    val assistantCreatedAt: Long,
    val sessionId: String,
    val scopeGeneration: Long,
    val restoreGeneration: Long,
)

internal fun AssistantEntity?.foregroundModelBinding(): AgentModelRouter.Binding? =
    this?.modelId?.let { AgentModelRouter.Binding(providerId.orEmpty(), it) }

internal fun AgentModelRouter.Binding?.resolveForegroundReference(
    providers: List<ProviderConfig>,
    inherited: ModelReference?,
): ModelReference? {
    if (this == null) return inherited
    return when (val route = AgentModelRouter.inspect(AgentModelRouter.Role.FOREGROUND, this, providers)) {
        is AgentModelRouter.Route.Selected -> ModelReference(route.provider.id, route.model.id)
        is AgentModelRouter.Route.Unavailable, AgentModelRouter.Route.Inherited -> null
    }
}
