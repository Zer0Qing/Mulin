package io.zer0.muse.schedule

import io.zer0.memory.runtime.ConversationMemoryAuthorization
import java.util.concurrent.atomic.AtomicBoolean

internal class GroupMemoryPrompt(
    val text: String,
    private val ticket: ConversationMemoryAuthorization.Ticket,
    private val sourcesAreCurrent: suspend () -> Boolean,
) {
    private val invalidated = AtomicBoolean(false)

    fun ticketIsCurrent(): Boolean = !invalidated.get() && ticket.isCurrent()

    suspend fun isCurrent(): Boolean {
        if (ticketIsCurrent() && sourcesAreCurrent() && ticketIsCurrent()) return true
        // An earlier request or tool result can still carry data from the invalidated snapshot.
        invalidated.set(true)
        return false
    }

    suspend fun requireCurrent() {
        if (!isCurrent()) throw GroupMemoryInvalidated()
    }
}

internal class GroupMemoryInvalidated : IllegalStateException("Group memory authorization or source changed")
