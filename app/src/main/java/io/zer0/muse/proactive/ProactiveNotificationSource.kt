package io.zer0.muse.proactive

import androidx.room.withTransaction
import io.zer0.ai.core.MessageRole
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.proactive.OutcomeState
import io.zer0.muse.data.proactive.ProactiveOutcomeRepository
import io.zer0.muse.data.proactive.ProactiveRelationRepository
import io.zer0.muse.data.session.MuseDb
import kotlinx.coroutines.flow.first

internal data class ProactiveNotificationSource(
    val outcomeId: String,
    val sessionId: String,
    val assistantId: String,
    val messageId: String,
    val inboxMessageId: String?,
    val sessionCreatedAt: Long,
    val sentAt: Long,
    val messageCreatedAt: Long,
)

internal class ProactiveNotificationSources(private val database: MuseDb) {
    private val outcomes = ProactiveOutcomeRepository(
        database.proactiveOutcomeDao(),
        ProactiveRelationRepository(database.proactiveRelationDao()),
    )

    suspend fun findConversation(sessionId: String, outcomeId: String, generation: Long): ProactiveNotificationSource? =
        find(outcomeId, generation)?.takeIf { it.inboxMessageId == null && it.sessionId == sessionId }

    suspend fun findInbox(outcomeId: String, generation: Long): ProactiveNotificationSource? =
        find(outcomeId, generation)?.takeIf { it.inboxMessageId != null }

    private suspend fun find(outcomeId: String, generation: Long): ProactiveNotificationSource? = database.withTransaction {
        if (!isGenerationCurrent(generation)) return@withTransaction null
        read(outcomeId)?.takeIf { isGenerationCurrent(generation) }
    }

    suspend fun markOpened(source: ProactiveNotificationSource, generation: Long, isCurrent: () -> Boolean): Boolean =
        database.withTransaction {
            if (!isGenerationCurrent(generation) || !isCurrent()) return@withTransaction false
            if (read(source.outcomeId) != source || !isGenerationCurrent(generation) || !isCurrent()) {
                return@withTransaction false
            }
            val changed = outcomes.resolve(source.outcomeId, OutcomeState.OPENED, System.currentTimeMillis())
            // Roll back feedback if the navigation or the database changed during the write.
            check(isGenerationCurrent(generation) && isCurrent())
            changed == 1
        }

    private suspend fun read(outcomeId: String): ProactiveNotificationSource? {
        val outcome = database.proactiveOutcomeDao().getById(outcomeId) ?: return null
        val messageId = outcome.messageId?.takeIf(String::isNotBlank) ?: return null
        val session = database.sessionDao().getById(outcome.sessionId) ?: return null
        if (session.deletedAt != null || session.isMiniPhone || session.externalA2aSession ||
            session.assistantId != outcome.assistantId || database.assistantDao().getById(outcome.assistantId)?.enabled != true
        ) return null

        val inboxMessageId: String?
        val messageCreatedAt: Long
        if (messageId.startsWith("proactive-inbox:")) {
            val targetInboxId = "local-user:$messageId"
            inboxMessageId = targetInboxId
            val message = database.agentMessageDao().observeUserInboxMessage(targetInboxId).first() ?: return null
            if (message.fromAgentId != outcome.assistantId || message.originSessionId != session.id ||
                message.sourceMessageId != messageId
            ) return null
            messageCreatedAt = message.createdAt
        } else {
            inboxMessageId = null
            val message = database.messageDao().getByMessageId(messageId) ?: return null
            if (message.sessionId != session.id || message.deletedAt != null || message.superseded ||
                message.role != MessageRole.ASSISTANT.name
            ) return null
            messageCreatedAt = message.createdAt
        }
        return ProactiveNotificationSource(
            outcomeId = outcome.id,
            sessionId = session.id,
            assistantId = outcome.assistantId,
            messageId = messageId,
            inboxMessageId = inboxMessageId,
            sessionCreatedAt = session.createdAt,
            sentAt = outcome.sentAt,
            messageCreatedAt = messageCreatedAt,
        )
    }

    private fun isGenerationCurrent(generation: Long): Boolean =
        !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation
}
