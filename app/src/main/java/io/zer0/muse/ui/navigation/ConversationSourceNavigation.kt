package io.zer0.muse.ui.navigation

import androidx.lifecycle.Lifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.toRoute
import io.zer0.common.ProcessWriteGate
import io.zer0.memory.runtime.ConversationMemoryAuthorization
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.chat.canAcceptBriefingDraft
import io.zer0.muse.ui.chat.effectiveChatSessionId

internal fun NavHostController.isActiveSource(entry: NavBackStackEntry): Boolean =
    currentBackStackEntry === entry && entry.lifecycle.currentState == Lifecycle.State.RESUMED

internal fun NavHostController.openInboxExecution(
    entry: NavBackStackEntry,
    taskId: String,
    executionId: String,
): Boolean {
    if (!isActiveSource(entry) || taskId.isBlank() || executionId.isBlank()) return false
    val route = ScheduledTaskRoute(taskId, executionId)
    navigateSingleTop(route)
    val opened = currentBackStackEntry ?: return false
    return opened.destination.hasRoute<ScheduledTaskRoute>() && opened.toRoute<ScheduledTaskRoute>() == route
}

internal suspend fun NavHostController.openInboxTask(
    entry: NavBackStackEntry,
    chat: ChatViewModel,
    sessionId: String,
    taskId: String,
): Boolean {
    if (!isActiveSource(entry) || !chat.openAgentTaskFromInbox(sessionId, taskId) { isActiveSource(entry) }) return false
    val pending = chat.pendingAgentTask.value ?: return false
    if (pending.sessionId != sessionId || pending.taskId != taskId) return false
    if (isActiveSource(entry) && effectiveChatSessionId(chat.state.value) == sessionId) {
        if (!popBackStack(HomeRoute, inclusive = false)) navigateSingleTop(HomeRoute)
        if (currentDestination?.hasRoute<HomeRoute>() == true) return true
    }
    chat.consumePendingAgentTask(pending)
    return false
}

internal suspend fun NavHostController.openInboxConversation(
    entry: NavBackStackEntry,
    chat: ChatViewModel,
    sessionId: String,
    messageId: String?,
): Boolean {
    if (!isActiveSource(entry) || !chat.openSearchResult(sessionId, messageId)) return false
    if (effectiveChatSessionId(chat.state.value) != sessionId) return false
    if (isActiveSource(entry)) {
        navigateSingleTop(ChatDetailRoute)
        if (currentDestination?.hasRoute<ChatDetailRoute>() == true) return true
    }
    if (messageId != null) chat.cancelMessageLocation()
    return false
}

internal suspend fun NavHostController.openBriefingDiscussion(
    entry: NavBackStackEntry,
    chat: ChatViewModel,
    sessionId: String,
    draft: String,
    canOpen: suspend () -> Boolean,
): Boolean {
    val generation = ProcessWriteGate.generation
    fun current() = isActiveSource(entry) && !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation

    if (draft.isBlank() || !current() || !chat.state.value.canAcceptBriefingDraft()) return false
    if (effectiveChatSessionId(chat.state.value) == sessionId && chat.state.value.isSessionLocked) return false
    val source = chat.composerRecipient() ?: return false
    val assistant = chat.briefingOwner(sessionId)?.takeIf { it.enabled } ?: return false
    val ticket = ConversationMemoryAuthorization.capture(assistant.id, sessionId) ?: return false
    suspend fun authorized(): Boolean {
        if (!current() || !ticket.isCurrent() || !canOpen() || !current()) return false
        val live = chat.briefingOwner(sessionId) ?: return false
        return current() && ticket.isCurrent() && live.enabled &&
            live.id == assistant.id && live.createdAt == assistant.createdAt
    }
    if (!authorized() || chat.composerRecipient() != source || !chat.state.value.canAcceptBriefingDraft()) return false
    if (!chat.openBriefingSource(sessionId, ::authorized)) return false
    val owner = chat.composerRecipient() ?: return false
    if (!authorized() || chat.composerRecipient() != owner) return false
    val state = chat.state.value
    val recipient = state.currentAssistant ?: return false
    if (!recipient.enabled || recipient.id != assistant.id || recipient.createdAt != assistant.createdAt) return false
    if (effectiveChatSessionId(state) != sessionId || state.isSessionLocked || !state.canAcceptBriefingDraft()) return false
    if (!chat.applyChatDraft(draft, sessionId, state.isAgentMode, replaceInput = "")) return false
    if (!current()) return false
    navigateSingleTop(ChatDetailRoute)
    return currentDestination?.hasRoute<ChatDetailRoute>() == true
}
