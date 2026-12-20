package io.zer0.muse.ui.chat

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.ai.core.ModelReference
import io.zer0.muse.data.ThinkingPolicyResolver
import io.zer0.muse.ui.assistant.reasoningLevelLabelRes
import io.zer0.muse.R
import io.zer0.muse.ui.assistant.ChatModelScopeActions
import io.zer0.muse.ui.assistant.Ui106ModelPicker
import io.zer0.muse.ui.assistant.Ui106ModelRefresh
import io.zer0.muse.ui.model.ChatModelScope
import io.zer0.muse.ui.model.affectsSession
import io.zer0.muse.ui.navigation.LocalUi107Navigation
import io.zer0.muse.ui.onboarding.firstChatChoices

@Composable
internal fun ConversationModelPicker(
    viewModel: ChatViewModel,
    state: ChatUiState,
    onDismiss: () -> Unit,
    setupProviderId: String? = null,
) {
    val liveOrigin = viewModel.modelPickerOrigin(state)
    val origin = remember { liveOrigin }
    if (origin == null || liveOrigin != origin) {
        LaunchedEffect(liveOrigin) { onDismiss() }
        return
    }
    val navigation = LocalUi107Navigation.current
    val resources = LocalResources.current
    val selection = viewModel.modelPickerSelection(state)
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val actualModel = remember(messages, state.providers) { resolveLastAssistantModel(messages, state.providers) }
    val selectionWithActual = selection.copy(actual = actualModel ?: selection.actual)
    val assistantName = state.currentAssistant
        ?.takeIf { it.enabled && it.id == origin.assistantId }
        ?.name?.takeIf(String::isNotBlank)
    val scopes = buildList {
        add(ChatModelScope.SESSION)
        if (setupProviderId == null) {
            if (assistantName != null) add(ChatModelScope.ASSISTANT)
            add(ChatModelScope.GLOBAL)
        }
    }
    var browsingProviderId by rememberSaveable(origin.sessionId, setupProviderId) { mutableStateOf(setupProviderId) }
    val providers = if (setupProviderId == null) {
        state.providers
    } else {
        state.providers.mapNotNull { provider ->
            val choices = provider.firstChatChoices()
            provider.copy(models = choices).takeIf { choices.isNotEmpty() }
        }
    }
    Ui106ModelPicker(
        providers = providers,
        title = stringResource(R.string.ui106_models_switch),
        selection = selectionWithActual,
        onDismiss = onDismiss,
        sessionScope = true,
        header = {
            val assistant = state.currentAssistant
            val source = conversationModelSource(
                sessionOverride = selection.hasSessionOverride,
                assistantProvider = assistant?.providerId,
                assistantModel = assistant?.modelId,
            )
            Text(
                text = stringResource(source),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        hasDraftImages = state.pendingImages.isNotEmpty(),
        refresh = Ui106ModelRefresh(
            providerId = browsingProviderId ?: selection.current?.providerId ?: state.activeProviderId,
            onBrowseProvider = { browsingProviderId = it },
            onRefresh = viewModel::refreshModels,
            fetching = state.isFetchingModels,
            error = state.fetchModelsError,
        ),
        scopedActions = ChatModelScopeActions(
            assistantName = assistantName,
            scopes = scopes,
            onApply = { scope, model -> viewModel.applyScopedChatModel(origin, scope, model) },
            nextTurnReceipt = { scope, provider, model ->
                val assistant = state.currentAssistant
                val hasAssistantBinding = !assistant?.providerId.isNullOrBlank() || !assistant?.modelId.isNullOrBlank()
                if (!scope.affectsSession(selection.hasSessionOverride, hasAssistantBinding) ||
                    selection.current == ModelReference(provider.id, model.id)
                ) {
                    null
                } else {
                    val previous = viewModel.previewConversationReasoning(state)
                    val target = ThinkingPolicyResolver.resolve(previous.selection, model, provider)
                    val level = target.effective
                    val reasoning = when {
                        level == previous.effective -> null
                        level == null -> resources.getString(R.string.thinking_limit_unsupported)
                        else -> resources.getString(R.string.model_switch_next_thinking, resources.getString(reasoningLevelLabelRes(level)))
                    }
                    val modelLabel = resources.getString(
                        R.string.model_switch_next_turn,
                        model.name.ifBlank { model.id },
                        provider.displayName.ifBlank { provider.id },
                    )
                    listOfNotNull(modelLabel, reasoning).joinToString("\n")
                }
            },
            onOpenLocalModels = navigation?.openLocalModels,
            onOpenProviders = navigation?.openModelProviders,
        ),
    )
}

/** 会话和默认设置即使选中同一个模型，仍应按实际绑定显示来源。 */
@androidx.annotation.StringRes
internal fun conversationModelSource(sessionOverride: Boolean, assistantProvider: String?, assistantModel: String?): Int = when {
    sessionOverride -> R.string.settings141_chat_model_session
    !assistantProvider.isNullOrBlank() || !assistantModel.isNullOrBlank() -> R.string.settings141_chat_model_assistant
    else -> R.string.settings141_chat_model_default
}
