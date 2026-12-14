package io.zer0.muse.ui.model

import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelReference
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.hasProviderCredentials
import io.zer0.muse.ui.chat.canSubmitChat
import io.zer0.muse.ui.chat.supportsTextChat

internal enum class ChatModelScope { SESSION, ASSISTANT, GLOBAL, AGENT_FOREGROUND }

internal enum class ChatModelApplyResult { SAVED, STALE, UNAVAILABLE, DRAFT_REQUIRES_VISION, FAILED }

internal fun ChatModelScope.affectsSession(hasSessionOverride: Boolean, hasAssistantBinding: Boolean): Boolean =
    when (this) {
        ChatModelScope.SESSION, ChatModelScope.AGENT_FOREGROUND -> true
        ChatModelScope.ASSISTANT -> !hasSessionOverride
        ChatModelScope.GLOBAL -> !hasSessionOverride && !hasAssistantBinding
    }

internal fun ProviderConfig.isSelectableChatModel(model: Model): Boolean =
    canSubmitChat() && hasProviderCredentials(model.id) && model.id.isNotBlank() &&
        model.id !in hiddenModelIds && !model.catalogUnavailable && model.supportsTextChat()

internal fun List<ProviderConfig>.selectableChatModel(reference: ModelReference): Model? =
    singleOrNull { it.id == reference.providerId }?.let { provider ->
        provider.models.firstOrNull { it.id == reference.modelId && provider.isSelectableChatModel(it) }
    }
