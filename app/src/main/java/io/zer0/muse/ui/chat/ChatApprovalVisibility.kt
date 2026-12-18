package io.zer0.muse.ui.chat

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

internal enum class ChatApprovalNoticeAction { POST, REMOVE, KEEP }

internal class ChatApprovalVisibility {
    private class Registration(val sessionId: String)

    private val registrations = MutableStateFlow<Set<Registration>>(emptySet())
    val visibleSessions = registrations.map { placements -> placements.map { it.sessionId }.toSet() }.distinctUntilChanged()

    fun enter(sessionId: String): AutoCloseable {
        val registration = Registration(sessionId)
        registrations.update { it + registration }
        return AutoCloseable { registrations.update { it - registration } }
    }

    fun notificationAction(sessionId: String, appForeground: Boolean): ChatApprovalNoticeAction {
        val visible = registrations.value
        return when {
            !appForeground -> ChatApprovalNoticeAction.POST
            visible.any { it.sessionId == sessionId } -> ChatApprovalNoticeAction.REMOVE
            visible.isNotEmpty() -> ChatApprovalNoticeAction.POST
            // During navigation a resumed conversation may not yet have registered.
            else -> ChatApprovalNoticeAction.KEEP
        }
    }
}

internal val chatApprovalVisibility = ChatApprovalVisibility()
