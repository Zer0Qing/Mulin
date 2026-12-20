package io.zer0.muse.memory

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.memory.runtime.ConversationMemoryAuthorization
import io.zer0.memory.runtime.MemoryScopeKey

internal class ConversationMemoryHistory {
    data class Snapshot(
        val scope: MemoryScopeKey,
        val authorization: ConversationMemoryAuthorization.Ticket,
        val messages: List<UIMessage>,
    )

    private val sessions = LinkedHashMap<String, Snapshot>(16, 0.75f, true)

    @Synchronized
    fun record(
        sessionId: String,
        scope: MemoryScopeKey,
        authorization: ConversationMemoryAuthorization.Ticket,
        user: UIMessage,
        reply: UIMessage,
    ): Snapshot? {
        if (!authorization.isCurrent() || user.role != MessageRole.USER || reply.role != MessageRole.ASSISTANT) return null
        if (io.zer0.muse.tools.MemoryActions.skipExtraction(user.content)) return null
        val existing = sessions[sessionId]?.takeIf { it.scope == scope && it.authorization == authorization }
        val history = (existing?.messages.orEmpty().filterNot { it.id == user.id || it.id == reply.id } + listOf(user, reply))
            .takeLast(MAX_MESSAGES)
        val snapshot = Snapshot(scope, authorization, history)
        sessions[sessionId] = snapshot
        if (sessions.size > MAX_SESSIONS) sessions.remove(sessions.keys.first())
        return snapshot
    }

    @Synchronized
    fun current(sessionId: String): Snapshot? = sessions[sessionId]?.takeIf { it.authorization.isCurrent() }

    @Synchronized
    fun discard(sessionId: String) {
        sessions.remove(sessionId)
    }

    private companion object {
        const val MAX_SESSIONS = 32
        const val MAX_MESSAGES = 80
    }
}
