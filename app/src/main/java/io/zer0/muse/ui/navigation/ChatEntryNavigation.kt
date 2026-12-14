package io.zer0.muse.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.plugin.ToolPkgEvents
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.quicknotes.QuickNoteChatActions
import io.zer0.muse.ui.quicknotes.QuickNoteChatRecipient
import io.zer0.muse.ui.quicknotes.finishQuickNoteChatHandoff
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun NavHostController.rememberOpenConversationSource(
    entry: NavBackStackEntry,
    viewModel: ChatViewModel,
): (String, String?) -> Unit {
    val scope = rememberCoroutineScope()
    var pending by remember(entry) { mutableStateOf<Job?>(null) }
    return { sessionId, messageId ->
        if (currentBackStackEntry == entry && pending?.isActive != true) {
            pending = scope.launch {
                val opened = viewModel.openSearchResult(sessionId, messageId)
                if (currentBackStackEntry == entry) {
                    if (opened) {
                        navigateSingleTop(ChatDetailRoute)
                    } else {
                        MuseToast.show(context.getString(R.string.chat_open_session_failed))
                    }
                }
            }
        }
    }
}

@Composable
internal fun NavHostController.rememberSendQuickNote(
    entry: NavBackStackEntry,
    viewModel: ChatViewModel,
    draftGuard: (suspend (AssistantEntity) -> Boolean)? = null,
): QuickNoteChatActions {
    val scope = rememberCoroutineScope()
    val assistants: AssistantRepository = koinInject()
    val settings: SettingsRepository = koinInject()
    val sessions: SessionRepository = koinInject()
    val defaultRecipient by remember(settings, assistants) {
        combine(settings.defaultAssistantIdFlow, assistants.observeAll) { id, list ->
            list.firstOrNull { it.id == id.ifBlank { "default" } && it.enabled && it.name.isNotBlank() }
                ?.let { QuickNoteChatRecipient(it.id, it.name) }
        }
    }.collectAsStateWithLifecycle(initialValue = null)
    var pending by remember(entry) { mutableStateOf<Job?>(null) }

    fun AssistantEntity?.enabledWithIdentity(recipient: QuickNoteChatRecipient): Boolean =
        this != null && enabled && id == recipient.id && name == recipient.name

    return QuickNoteChatActions(defaultRecipient, opening = pending != null) open@{ text, confirmedRecipient ->
        if (currentBackStackEntry != entry || pending != null) return@open
        pending = scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (draftGuard != null) {
                    val opened = confirmedRecipient == null && !text.canSendTextAlone && resultOf {
                        openGuardedNewChatDraft(entry, viewModel, assistants, sessions, text.text, draftGuard)
                    }.onError { _, error ->
                        Logger.w("KnowledgeReader", "Could not open the selected passage as a draft", error)
                    }.getOrNull() == true
                    if (currentBackStackEntry == entry) {
                        if (opened) {
                            navigateSingleTop(ChatDetailRoute)
                        } else {
                            MuseToast.show(context.getString(R.string.ui106_handoff_draft_unavailable))
                        }
                    }
                    return@launch
                }
                val sourceId = viewModel.state.value.currentSessionId
                var draftId: String? = null
                var draftOwner: String? = null
                val draft = viewModel.createChatDraft(text.text) {
                    val state = viewModel.state.value
                    draftId = state.currentSessionId?.takeIf { it != sourceId && !state.isAgentMode }
                    draftOwner = viewModel.composerRecipient()
                }
                try {
                    draft.join()
                } finally {
                    if (draft.isActive) draft.cancel()
                }
                val id = draftId ?: return@launch
                val owner = draftOwner ?: return@launch
                finishQuickNoteChatHandoff(
                    text = text,
                    confirmedRecipient = confirmedRecipient,
                    showingDraft = {
                        currentBackStackEntry == entry && viewModel.composerRecipient() == owner
                    },
                    canSendTo = { requested ->
                        resultOf {
                            val session = sessions.getSessionById(id)
                            val assistant = assistants.getById(requested.id)
                            val defaultId = settings.getDefaultAssistantId().ifBlank { "default" }
                            val state = viewModel.state.value
                            defaultId == requested.id && assistant.enabledWithIdentity(requested) &&
                                session != null && session.assistantId == requested.id && !session.archived &&
                                session.deletedAt == null && session.messageCount == 0 &&
                                state.currentSessionId == id && state.currentAssistant.enabledWithIdentity(requested) &&
                                !state.isAgentMode && !state.isDrawMode && !state.isSessionLocked && !state.isStreaming &&
                                state.input == text.text && state.pendingImages.isEmpty() && state.pendingDocuments.isEmpty() &&
                                state.replyingTo == null && state.replyQuoteOverride == null &&
                                viewModel.modelPickerSelection(state).current != null && ToolPkgEvents.inputs().isEmpty()
                        }.onError { _, error ->
                            Logger.w("QuickNotes", "Could not verify the recipient of the note", error)
                        }.getOrNull() == true
                    },
                    send = viewModel::send,
                    open = { keptAsDraft ->
                        navigateSingleTop(ChatDetailRoute)
                        if (keptAsDraft) MuseToast.show(context.getString(R.string.ux89_notes_kept_as_draft))
                    },
                )
            } finally {
                pending = null
            }
        }
        pending?.start()
    }
}

@Composable
internal fun NavHostController.rememberOpenArtifactDraft(
    entry: NavBackStackEntry,
    viewModel: ChatViewModel,
): suspend (String, suspend () -> Boolean) -> Boolean {
    val assistants: AssistantRepository = koinInject()
    val sessions: SessionRepository = koinInject()
    return { content, authorize ->
        val opened = resultOf {
            openGuardedNewChatDraft(entry, viewModel, assistants, sessions, content) { authorize() }
        }.onError { _, error ->
            Logger.w("ArtifactCenter", "Could not open the selected artifact version as a draft", error)
        }.getOrNull() == true
        if (opened && currentBackStackEntry === entry) {
            navigateSingleTop(ChatDetailRoute)
            true
        } else {
            false
        }
    }
}

private suspend fun NavHostController.openGuardedNewChatDraft(
    entry: NavBackStackEntry,
    viewModel: ChatViewModel,
    assistants: AssistantRepository,
    sessions: SessionRepository,
    content: String,
    draftGuard: suspend (AssistantEntity) -> Boolean,
): Boolean {
    if (content.isBlank()) return false
    val source = viewModel.state.value
    val assistantId = source.currentAssistant?.id ?: return false
    val sourceOwner = viewModel.composerRecipient() ?: return false
    val generation = ProcessWriteGate.generation

    fun routeIsCurrent() = currentBackStackEntry == entry && !ProcessWriteGate.restoring &&
        ProcessWriteGate.generation == generation

    suspend fun canUseSource(): Boolean {
        val assistant = assistants.getById(assistantId) ?: return false
        return assistant.enabled && draftGuard(assistant)
    }

    if (source.isSwitchingSession || !canUseSource() || !routeIsCurrent() ||
        viewModel.composerRecipient() != sourceOwner
    ) return false

    // Create a fresh session so even a reusable empty conversation keeps its own composer state.
    val sessionId = sessions.createSession(assistantId = assistantId)
    if (!routeIsCurrent() || viewModel.composerRecipient() != sourceOwner) return false

    // The owner-checked switch rejects a missing assistant instead of opening a fallback assistant.
    if (viewModel.openWidgetConversation(assistantId, sessionId, messageId = null) !=
        ChatViewModel.NotificationDestination.CHAT
    ) return false

    if (!routeIsCurrent()) return false
    val session = sessions.getSessionById(sessionId) ?: return false
    if (session.assistantId != assistantId || session.archived || session.deletedAt != null ||
        session.messageCount != 0 || !canUseSource() || !routeIsCurrent()
    ) return false

    val state = viewModel.state.value
    return state.currentSessionId == sessionId && state.currentAssistant?.id == assistantId &&
        !state.isAgentMode && !state.isSwitchingSession && !state.isSessionLocked && !state.isStreaming &&
        !state.hasDraft && state.inputHistoryDraft == null && state.pendingImages.isEmpty() && state.pendingDocuments.isEmpty() &&
        state.replyingTo == null && state.replyQuoteOverride == null &&
        viewModel.applyChatDraft(content, sessionId, isAgentMode = false, replaceInput = "")
}
