package io.zer0.muse.data

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.memory.runtime.ConversationMemoryAuthorization
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.chat.ConversationTree
import io.zer0.muse.data.chat.ConversationTreeSnapshotStore
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.SessionRepository
import kotlinx.coroutines.flow.first
import kotlin.uuid.Uuid

internal class BriefingConversations(
    private val settings: SettingsRepository,
    private val sessions: SessionRepository,
    private val assistants: AssistantRepository,
    private val trees: ConversationTreeSnapshotStore,
) {
    data class Material(val source: BriefingSource, val assistantId: String, val assistantName: String, val text: String)

    suspend fun material(from: Long, until: Long, alreadyIncluded: Set<String> = emptySet()): Material? {
        if (!settings.memoryEnabledFlow.first()) return null
        val space = settings.currentSpaceIdFlow.first()
        for (message in sessions.getBriefingSourceCandidates(from, until)) {
            if (message.id in alreadyIncluded) continue
            val session = sessions.getSessionById(message.sessionId) ?: continue
            val assistant = assistants.getById(session.assistantId) ?: continue
            if (!assistant.enabled || !assistant.memoryEnabled) continue
            val source = BriefingSource(session.id, message.id, space, briefingDigest(message.content))
            val text = sourceExcerpt(source, assistant.id, space) ?: continue
            return Material(source, assistant.id, assistant.name, text)
        }
        return null
    }

    suspend fun continueWith(entry: DailyBriefingRecord, assistantId: String, title: String): String? {
        val sessionId = entry.continuationId(assistantId)
        settings.saveBriefingContinuation(sessionId, entry.id)
        val saved = sessions.openBriefingConversation(
            sessionId,
            assistantId,
            title,
            UIMessage(
                id = Uuid.parse(briefingSeedId(sessionId)),
                role = MessageRole.ASSISTANT,
                content = entry.text,
                createdAt = System.currentTimeMillis(),
            ),
        )
        return sessionId.takeIf { saved }
    }

    suspend fun sourceExcerpt(source: BriefingSource, assistantId: String, spaceId: String): String? {
        if (source.spaceId != spaceId || settings.currentSpaceIdFlow.first() != spaceId ||
            !settings.memoryEnabledFlow.first()
        ) return null
        val ticket = ConversationMemoryAuthorization.capture(assistantId, source.sessionId) ?: return null
        val assistant = assistants.getById(assistantId)
        if (assistant?.enabled != true || !assistant.memoryEnabled) return null
        val session = sessions.getSessionById(source.sessionId) ?: return null
        if (session.deletedAt != null || session.ignoreMemory || session.assistantId != assistantId ||
            session.externalA2aSession || session.isMiniPhone
        ) return null
        val message = sessions.getMessageById(source.messageId) ?: return null
        if (!message.matches(source)) return null
        val authorizedSince = maxOf(
            settings.memoryPolicyChangedAtFlow.first(), assistant.memoryPolicyChangedAt, session.memoryPolicyChangedAt,
            settings.currentSpaceChangedAtFlow.first(),
        )
        if (message.createdAt <= authorizedSince) return null
        if (!isSelected(message)) return null
        if (!ticket.isCurrent() || settings.currentSpaceIdFlow.first() != spaceId) return null
        return message.content.trim().take(MAX_EXCERPT).takeIf { it.isNotBlank() }
    }

    private suspend fun isSelected(message: MessageEntity): Boolean {
        val previous = trees.load(message.sessionId)
        return ConversationTree.build(sessions.getAllMessagesForWarmup(message.sessionId), previous)
            .displayMessages.any { it.role == MessageRole.USER && it.id.toString() == message.id }
    }

    private fun MessageEntity.matches(source: BriefingSource): Boolean =
        sessionId == source.sessionId && deletedAt == null && role == MessageRole.USER.name &&
            briefingDigest(content) == source.contentDigest

    companion object {
        private const val MAX_EXCERPT = 180
    }
}

internal fun briefingSeedId(sessionId: String): String = DailyBriefingRecord.stableUuid("briefing-seed:$sessionId")

internal fun briefingDigest(content: String): String = io.zer0.common.Hashing.sha256Hex(content)
