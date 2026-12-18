package io.zer0.muse.ui.agentbot

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import io.zer0.ai.core.ModelReference
import io.zer0.muse.ui.model.affectsSession
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.ui.assistant.ChatModelPickerSelection
import io.zer0.muse.ui.assistant.ChatModelScopeActions
import io.zer0.muse.ui.assistant.Ui106ModelPicker
import io.zer0.muse.ui.assistant.Ui106ModelRefresh
import io.zer0.muse.ui.chat.ChatUiState
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.model.ChatModelApplyResult
import io.zer0.muse.ui.model.ChatModelScope
import io.zer0.muse.ui.navigation.LocalUi107Navigation

@Composable
internal fun AgentForegroundModelPicker(
    chat: ChatViewModel,
    bot: AgentBotViewModel,
    state: ChatUiState,
    onDismiss: () -> Unit,
) {
    val assistant = state.currentAssistant?.takeIf { state.isAgentMode && !state.isSwitchingSession && it.enabled }
    val liveOrigin = assistant?.let { bot.foregroundPickerOrigin(it, state.agentSessionId) }
    val origin = remember { liveOrigin }
    val chatOrigin = remember { chat.modelPickerOrigin(state) }
    if (origin == null || assistant == null || origin != liveOrigin || chat.modelPickerOrigin(state) != chatOrigin) {
        LaunchedEffect(liveOrigin) { onDismiss() }
        return
    }
    val navigation = LocalUi107Navigation.current
    val resources = LocalResources.current
    val routes by bot.modelRoutes.collectAsStateWithLifecycle()
    val composer by bot.composer.collectAsStateWithLifecycle()
    val attachments by bot.liveComposerAttachments.collectAsStateWithLifecycle()
    val foreground = routes.foreground.takeIf { it.isConfigured }
    val global by remember(bot) { bot.observeForegroundPickerDefault() }.collectAsStateWithLifecycle(initialValue = null)
    val assistantDefault = assistant.foregroundModelBinding().resolveForegroundReference(state.providers, global)
    val current = foreground.resolveForegroundReference(state.providers, assistantDefault)
    var browsingProviderId by rememberSaveable { mutableStateOf<String?>(null) }

    fun isCurrent(): Boolean {
        val latest = chat.snapshot
        val owner = latest.currentAssistant ?: return false
        return latest.isAgentMode && !latest.isSwitchingSession && chat.modelPickerOrigin(latest) == chatOrigin &&
            bot.foregroundPickerOrigin(owner, latest.agentSessionId) == origin
    }

    val inherit: (suspend () -> ChatModelApplyResult)? = if (foreground != null) {
        { bot.applyForegroundPickerModel(origin, ChatModelScope.AGENT_FOREGROUND, null, ::isCurrent) }
    } else {
        null
    }

    Ui106ModelPicker(
        providers = state.providers,
        title = stringResource(R.string.ui106_models_switch),
        selection = ChatModelPickerSelection(global, current, hasSessionOverride = false, assistantDefault = assistantDefault),
        onDismiss = onDismiss,
        sessionScope = true,
        hasDraftImages = composer.pendingImages.isNotEmpty() ||
            attachments.any { it.mimeType.startsWith("image/", ignoreCase = true) },
        refresh = Ui106ModelRefresh(
            providerId = browsingProviderId ?: current?.providerId ?: state.activeProviderId,
            onBrowseProvider = { browsingProviderId = it },
            onRefresh = chat::refreshModels,
            fetching = state.isFetchingModels,
            error = state.fetchModelsError,
        ),
        scopedActions = ChatModelScopeActions(
            assistantName = assistant.name.takeIf(String::isNotBlank),
            scopes = buildList {
                add(ChatModelScope.AGENT_FOREGROUND)
                if (assistant.name.isNotBlank()) add(ChatModelScope.ASSISTANT)
                add(ChatModelScope.GLOBAL)
            },
            onApply = { scope, model -> bot.applyForegroundPickerModel(origin, scope, model, ::isCurrent) },
            nextTurnReceipt = { scope, provider, model ->
                if (scope.affectsSession(foreground != null, assistant.foregroundModelBinding()?.isConfigured == true) &&
                    current != ModelReference(provider.id, model.id)
                ) {
                    resources.getString(
                        R.string.model_switch_next_turn,
                        model.name.ifBlank { model.id },
                        provider.displayName.ifBlank { provider.id },
                    )
                } else {
                    null
                }
            },
            onInherit = inherit,
            onOpenLocalModels = navigation?.openLocalModels,
            onOpenProviders = navigation?.openModelProviders,
        ),
    )
}
