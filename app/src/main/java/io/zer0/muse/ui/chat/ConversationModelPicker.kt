package io.zer0.muse.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.ui.assistant.ChatModelScopeActions
import io.zer0.muse.ui.assistant.Ui106ModelPicker
import io.zer0.muse.ui.assistant.Ui106ModelRefresh
import io.zer0.muse.ui.model.ChatModelScope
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
    val selection = viewModel.modelPickerSelection(state)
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
        selection = selection,
        onDismiss = onDismiss,
        sessionScope = true,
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
            onOpenLocalModels = navigation?.openLocalModels,
            onOpenProviders = navigation?.openModelProviders,
        ),
    )
}
