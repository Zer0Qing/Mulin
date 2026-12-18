package io.zer0.muse.ui.onboarding

import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.hasProviderCredentials
import io.zer0.muse.R
import io.zer0.muse.data.provider.canCheckTextReply

internal enum class FirstChatModelStatus {
    READY,
    NO_PROVIDER,
    PROVIDER_NEEDS_SETUP,
    PROVIDER_DISABLED,
    NO_CHAT_MODELS,
    MODEL_NOT_SELECTED,
    MODEL_DISABLED,
    MODEL_UNAVAILABLE,
    STORAGE_UNREADABLE,
}

internal data class FirstChatModelSetup(
    val status: FirstChatModelStatus,
    val providerToEdit: ProviderConfig? = null,
    val providerWithChoices: ProviderConfig? = null,
    val selectedModel: Model? = null,
    val selectedProviderName: String? = null,
)

/** 首页下次发送目标的折叠规则：仅在首次使用、上次选择变化或权限缺失时展开。 */
internal data class NextSendModelDisclosure(
    val expanded: Boolean,
    val ready: Boolean,
    val modelName: String?,
    val providerName: String?,
    val repairMessage: Int?,
)

internal fun resolveNextSendModelDisclosure(
    setup: FirstChatModelSetup,
    firstUse: Boolean = false,
    selectionChanged: Boolean = false,
    workspacePermissionMissing: Boolean = false,
): NextSendModelDisclosure {
    val model = setup.selectedModel
    val ready = setup.status == FirstChatModelStatus.READY && model != null
    val repair = when {
        workspacePermissionMissing -> R.string.audit11_next_send_workspace_revoked
        !ready -> setup.status.firstChatSetupMessage
        else -> null
    }
    return NextSendModelDisclosure(
        expanded = firstUse || selectionChanged || workspacePermissionMissing || !ready,
        ready = ready,
        modelName = model?.name?.ifBlank { model.id }?.takeIf { ready },
        providerName = setup.selectedProviderName?.takeIf { it.isNotBlank() && ready },
        repairMessage = repair,
    )
}

internal fun ProviderConfig.firstChatChoices(): List<Model> = models.filter { model ->
    enabled && model.id !in hiddenModelIds && !model.catalogUnavailable &&
        model.canCheckTextReply() && hasProviderCredentials(model.id)
}

internal fun resolveOnboardingFirstChatModelSetup(
    providers: List<ProviderConfig>,
    unreadable: Boolean,
    providerId: String?,
    modelId: String?,
): FirstChatModelSetup {
    if (unreadable) return FirstChatModelSetup(FirstChatModelStatus.STORAGE_UNREADABLE)
    val selectedProvider = providers.firstOrNull { it.id == providerId }
    val selectedModel = selectedProvider?.let { provider ->
        provider.firstChatChoices().firstOrNull { it.id == modelId }?.copy(providerId = provider.id)
    }
    return resolveFirstChatModelSetup(
        providers = providers,
        requestedProviderId = providerId,
        requestedModelId = modelId,
        routeReady = selectedModel != null,
        allowHiddenChoices = false,
    ).copy(
        selectedModel = selectedModel,
        selectedProviderName = selectedProvider?.displayName?.ifBlank { selectedProvider.id },
    )
}

internal fun resolveFirstChatModelSetup(
    providers: List<ProviderConfig>,
    requestedProviderId: String?,
    requestedModelId: String?,
    routeReady: Boolean,
    allowHiddenChoices: Boolean = true,
): FirstChatModelSetup {
    if (routeReady) return FirstChatModelSetup(FirstChatModelStatus.READY)

    val requestedProvider = providers.firstOrNull { it.id == requestedProviderId }
    val providersWithChoices = providers.filter {
        (allowHiddenChoices || !it.hiddenFromSettings) && it.firstChatChoices().isNotEmpty()
    }
    val providerWithChoices = requestedProvider?.takeIf { it in providersWithChoices } ?: providersWithChoices.firstOrNull()
    val editableProviders = providers.filterNot(ProviderConfig::hiddenFromSettings)
    val configuredProviders = providers.filter { it.enabled && it.hasProviderCredentials() }
    val providerToEdit = requestedProvider?.takeUnless(ProviderConfig::hiddenFromSettings)
        ?: configuredProviders.firstOrNull { !it.hiddenFromSettings }
        ?: editableProviders.firstOrNull()

    val status = when {
        requestedProvider?.enabled == false -> FirstChatModelStatus.PROVIDER_DISABLED
        requestedModelId != null && requestedProvider != null && requestedModelId in requestedProvider.hiddenModelIds ->
            FirstChatModelStatus.MODEL_DISABLED
        requestedModelId != null && requestedProviderId != null && requestedProvider == null ->
            FirstChatModelStatus.MODEL_UNAVAILABLE
        requestedProvider != null && requestedProvider !in configuredProviders && requestedProvider !in providersWithChoices ->
            FirstChatModelStatus.PROVIDER_NEEDS_SETUP
        requestedModelId != null && (requestedProvider?.models?.isNotEmpty() == true || providerWithChoices != null) ->
            FirstChatModelStatus.MODEL_UNAVAILABLE
        providerWithChoices != null -> FirstChatModelStatus.MODEL_NOT_SELECTED
        configuredProviders.isNotEmpty() -> FirstChatModelStatus.NO_CHAT_MODELS
        providerToEdit?.enabled == false -> FirstChatModelStatus.PROVIDER_DISABLED
        providerToEdit != null -> FirstChatModelStatus.PROVIDER_NEEDS_SETUP
        else -> FirstChatModelStatus.NO_PROVIDER
    }
    return FirstChatModelSetup(status, providerToEdit, providerWithChoices)
}
