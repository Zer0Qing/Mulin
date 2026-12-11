package io.zer0.muse.ui.agentbot

import io.zer0.ai.core.FreeModelConfig
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.muse.data.agentbot.AgentModelRouter

internal sealed interface AgentForegroundAvailability {
    data object Checking : AgentForegroundAvailability
    data object ReadFailed : AgentForegroundAvailability
    data class Ready(val builtInFree: Boolean) : AgentForegroundAvailability
    data class NeedsSetup(val issue: AgentModelRouter.RouteIssue? = null) : AgentForegroundAvailability
}

internal data class AgentForegroundStatus(
    val availability: AgentForegroundAvailability = AgentForegroundAvailability.Checking,
    val modelLabel: String = "",
)

internal fun foregroundAvailability(provider: ProviderConfig?, model: Model?): AgentForegroundAvailability {
    if (provider == null) return AgentForegroundAvailability.NeedsSetup()
    if (model == null) return AgentForegroundAvailability.NeedsSetup(AgentModelRouter.RouteIssue.MODEL_MISSING)
    val role = AgentModelRouter.Role.FOREGROUND
    val route = AgentModelRouter.inspect(role, AgentModelRouter.Binding(provider.id, model.id), listOf(provider))
    return when (route) {
        is AgentModelRouter.Route.Selected -> {
            val freeProvider = FreeModelConfig.isFreeProvider(
                provider.id, provider.resolvedBaseUrl(), provider.apiKey, provider.hiddenFromSettings,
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
