package io.zer0.muse.ui.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.hasProviderCredentials
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.ui.chat.canSubmitChat
import io.zer0.muse.ui.chat.resolveRequestedModelBinding
import io.zer0.muse.ui.chat.supportsTextChat
import io.zer0.muse.ui.common.animation.museSharedElement
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.AssistantAvatar
import io.zer0.muse.ui.common.settings.ChevronRight
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.MuseAvatarSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun assistantGlobalModelName(settings: SettingsRepository, providers: List<ProviderConfig>): String? {
    val binding by settings.defaultChatBindingFlow.collectAsStateWithLifecycle(initialValue = null)
    val activeProviderId by settings.activeProviderIdFlow.collectAsStateWithLifecycle(initialValue = null)
    val modelId by settings.selectedModelIdFlow.collectAsStateWithLifecycle(initialValue = null)
    val available = providers.filter(ProviderConfig::canSubmitChat)
    val explicit = binding
    if (explicit != null) {
        return available.firstOrNull { it.id == explicit.providerId }?.let { provider ->
            provider.models.firstOrNull { it.id == explicit.modelId && it.supportsTextChat() && provider.hasProviderCredentials(it.id) }
        }?.name
    }
    val active = available.firstOrNull { it.id == activeProviderId } ?: available.firstOrNull(ProviderConfig::allowImplicitChatSelection)
    val models = active?.models.orEmpty().filter { it.supportsTextChat() }
    return (models.firstOrNull { it.id == modelId } ?: models.firstOrNull())?.name
}

@Composable
internal fun ui106AssistantModelLabel(
    assistant: AssistantEntity,
    providers: List<ProviderConfig>,
    globalModel: String?,
): String {
    val modelId = assistant.modelId?.takeIf(String::isNotBlank)
    val providerId = assistant.providerId?.takeIf(String::isNotBlank)
    if (providerId != null) {
        val provider = providers.firstOrNull { it.id == providerId && it.canSubmitChat() }
        val model = if (modelId == null) {
            provider?.models?.firstOrNull { it.supportsTextChat() }
        } else {
            resolveRequestedModelBinding(providers, providerId, modelId).model?.takeIf { it.supportsTextChat() }
        }
        return if (model != null && provider?.hasProviderCredentials(model.id) == true) {
            model.name
        } else {
            stringResource(R.string.ui107_assistant_model_unavailable)
        }
    }
    if (modelId != null) {
        val selected = assistant.exclusiveModelName(providers.filter(ProviderConfig::canSubmitChat))
        if (!selected.isNullOrBlank()) return selected
    }
    return globalModel?.takeIf { it.isNotBlank() }?.let {
        stringResource(R.string.assistant_detail_using_global_model, it)
    } ?: stringResource(R.string.assistant_detail_global_default)
}

@Composable
internal fun Ui106AssistantProfile(
    assistant: AssistantEntity,
    title: String,
    status: String?,
    onOpen: () -> Unit,
    model: String,
    onModel: (() -> Unit)? = null,
    onMore: (() -> Unit)? = null,
    moreLabel: String = "",
    avatarPreview: (() -> Unit)? = null,
    largeAvatar: Boolean = false,
) {
    CardGroup {
        item(
            onClick = onOpen,
            onLongClick = onMore,
            leadingContent = {
                val avatarSize = if (largeAvatar) MuseAvatarSize.botDetail else MuseAvatarSize.detail
                val avatarModifier = Modifier.museSharedElement(key = "assistant-avatar-" + assistant.id)
                if (avatarPreview == null) {
                    AssistantAvatar(assistant, avatarSize = avatarSize, modifier = avatarModifier)
                } else {
                    val previewLabel = stringResource(R.string.assistant_avatar_preview)
                    IconButton(
                        onClick = avatarPreview,
                        modifier = avatarModifier.size(avatarSize).semantics { contentDescription = previewLabel },
                    ) {
                        AssistantAvatar(assistant, avatarSize = avatarSize)
                    }
                }
            },
            headlineContent = {
                Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            },
            supportingContent = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                    if (status != null) {
                        Text(status, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                    if (assistant.summary.isNotBlank()) {
                        Text(assistant.summary, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                }
            },
            trailingContent = {
                if (onMore != null) {
                    MuseTactileButton(
                        icon = MuseIcons.moreVertical,
                        contentDescription = moreLabel,
                        onClick = onMore,
                        size = MuseIconSizes.touchTarget,
                        iconSize = MuseIconSizes.iconMedium,
                    )
                } else {
                    ChevronRight()
                }
            },
        )
        item(
            onClick = onModel,
            leadingContent = { Icon(MuseIcons.sparkle, null, Modifier.size(MuseIconSizes.iconMedium)) },
            headlineContent = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                    Text(stringResource(R.string.assistant_detail_exclusive_model))
                    Text(model, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            trailingContent = onModel?.let { { ChevronRight() } },
        )
    }
}
