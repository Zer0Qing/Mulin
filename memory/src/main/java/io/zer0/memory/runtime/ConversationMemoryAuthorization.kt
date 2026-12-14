package io.zer0.memory.runtime

import io.zer0.common.ProcessWriteGate

object ConversationMemoryAuthorization {
    private val global = Version()
    private val assistants = mutableMapOf<String, Version>()
    private val sessions = mutableMapOf<String, Version>()

    private class Version(var revision: Long = 0L, var changing: Int = 0)

    @ConsistentCopyVisibility
    data class Ticket internal constructor(
        val assistantId: String,
        val sessionId: String?,
        internal val global: Long,
        internal val assistant: Long,
        internal val session: Long,
        internal val restore: Long,
    ) {
        fun isCurrent(): Boolean = this == capture(assistantId, sessionId)
    }

    @Synchronized
    fun capture(assistantId: String, sessionId: String? = null): Ticket? {
        val assistant = assistants[assistantId]
        val session = sessionId?.let(sessions::get)
        if (global.changing > 0 || (assistant?.changing ?: 0) > 0 || (session?.changing ?: 0) > 0 ||
            ProcessWriteGate.restoring
        ) {
            return null
        }
        return Ticket(
            assistantId,
            sessionId,
            global.revision,
            assistant?.revision ?: 0,
            session?.revision ?: 0,
            ProcessWriteGate.generation,
        )
    }

    suspend fun <T> changeGlobal(update: suspend () -> T): T = change(global, update)

    suspend fun <T> changeAssistant(assistantId: String, update: suspend () -> T): T =
        change(synchronized(this) { assistants.getOrPut(assistantId) { Version() } }, update)

    suspend fun <T> changeSession(sessionId: String, update: suspend () -> T): T =
        change(synchronized(this) { sessions.getOrPut(sessionId) { Version() } }, update)

    private suspend fun <T> change(version: Version, update: suspend () -> T): T {
        synchronized(this) {
            version.revision++
            version.changing++
        }
        try {
            return update()
        } finally {
            synchronized(this) {
                version.revision++
                version.changing--
            }
        }
    }
}
