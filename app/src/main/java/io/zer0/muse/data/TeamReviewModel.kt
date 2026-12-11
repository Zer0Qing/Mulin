package io.zer0.muse.data

import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelReference
import io.zer0.ai.core.ProviderConfig

internal data class TeamReviewTarget(val provider: ProviderConfig, val model: Model) {
    val reference get() = ModelReference(provider.id, model.id)
    val providerName get() = provider.displayName.ifBlank { provider.id }
    val modelName get() = model.name.ifBlank { model.id }

    fun matchesDestination(other: TeamReviewTarget): Boolean =
        reference == other.reference && provider.type == other.provider.type && provider.baseUrl == other.provider.baseUrl
}

internal data class TeamReviewSettings(
    val enabled: Boolean,
    val selectedModelId: String?,
    val choices: List<ProviderConfig>,
    val mainModel: TeamReviewTarget?,
    val target: TeamReviewTarget?,
) {
    val followsMainModel: Boolean get() = selectedModelId.isNullOrBlank()
}

internal fun resolveTeamReviewSettings(
    providers: List<ProviderConfig>,
    activeProviderId: String?,
    mainModelId: String?,
    reviewProviderId: String?,
    reviewModelId: String?,
    enabled: Boolean,
): TeamReviewSettings {
    val activeProviders = providers.filter { it.enabled }
    val active = activeProviders.firstOrNull { it.id == activeProviderId } ?: activeProviders.firstOrNull()
    val mainModel = active?.let { provider ->
        (provider.models.firstOrNull { it.id == mainModelId } ?: provider.models.firstOrNull())
            ?.takeIf(Model::supportsTeamReview)?.let { TeamReviewTarget(provider, it) }
    }
    val choices = activeProviders.mapNotNull { provider ->
        val models = provider.models.filter(Model::supportsTeamReview)
        provider.copy(models = models).takeIf { models.isNotEmpty() }
    }
    val target = when {
        reviewModelId.isNullOrBlank() -> mainModel
        !reviewProviderId.isNullOrBlank() -> activeProviders.firstOrNull { it.id == reviewProviderId }?.reviewTarget(reviewModelId)
        else -> {
            // A legacy id can safely identify a route only when exactly one configured provider owns it.
            providers.filter { provider -> provider.models.any { it.id == reviewModelId } }.singleOrNull()
                ?.takeIf { it.enabled }?.reviewTarget(reviewModelId)
        }
    }
    return TeamReviewSettings(enabled, reviewModelId, choices, mainModel, target)
}

private fun Model.supportsTeamReview(): Boolean = "text" in inputModalities && "text" in outputModalities

private fun ProviderConfig.reviewTarget(modelId: String): TeamReviewTarget? =
    models.firstOrNull { it.id == modelId && it.supportsTeamReview() }?.let { TeamReviewTarget(this, it) }
