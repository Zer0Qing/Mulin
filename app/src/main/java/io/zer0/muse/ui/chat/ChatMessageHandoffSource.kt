package io.zer0.muse.ui.chat

import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.chat.ConversationTree
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.agentbot.activeHandoffMessage
import io.zer0.muse.data.agentbot.handoffVersion
import io.zer0.muse.data.session.FavoriteAddress
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.transformer.MoodSkinParser

internal data class ChatMessageHandoffSource(
    val sourceSessionId: String,
    val sourceMessageId: String,
    val sourceBranchKey: String,
    val sourceVariantGroupId: String?,
    val sourceVariantIndex: Int,
    val sourceVariantCount: Int,
    val sourceSeq: Long,
    val sourceMessage: UIMessage,
    val sourceVersion: String,
    val sourceAssistantId: String,
    val generation: Long,
)

internal data class ChatMessageHandoffSelection(
    val sessionId: String,
    val message: UIMessage,
    val branchKey: String,
)

internal interface ChatMessageHandoffStore {
    suspend fun source(sessionId: String, message: UIMessage, generation: Long): MessageEntity?
    suspend fun owner(sessionId: String): String?
    suspend fun assistant(assistantId: String): AssistantEntity?
}

internal class DefaultChatMessageHandoffStore(
    private val sessions: SessionRepository,
    private val favoriteAddress: (String) -> FavoriteAddress?,
    private val assistantRepository: AssistantRepository,
) : ChatMessageHandoffStore {
    override suspend fun source(sessionId: String, message: UIMessage, generation: Long): MessageEntity? {
        val displayId = message.id.toString()
        return sessions.handoffSource(sessionId, displayId, message.createdAt, generation, favoriteAddress(displayId))
    }

    override suspend fun owner(sessionId: String): String? =
        sessions.getSessionById(sessionId)?.takeIf {
            !it.isAgentSession && !it.isMiniPhone && !it.archived && !it.externalA2aSession && it.deletedAt == null
        }?.assistantId

    override suspend fun assistant(assistantId: String): AssistantEntity? =
        assistantRepository.getById(assistantId)
}

internal suspend fun resolveChatMessageHandoffSource(
    store: ChatMessageHandoffStore,
    sessionId: String,
    message: UIMessage,
    conversationTree: ConversationTree,
    visibleMessages: List<UIMessage>,
): ChatMessageHandoffSource? {
    if (sessionId.isBlank() || message.content.isBlank()) return null
    if (visibleMessages.none { it.id == message.id }) return null
    if (conversationTree.displayMessages.none { it.id == message.id }) return null
    val generation = ProcessWriteGate.generation
    if (ProcessWriteGate.restoring) return null
    val owner = store.owner(sessionId)?.takeIf { it.isNotBlank() } ?: return null
    val row = store.source(sessionId, message, generation) ?: return null
    val stored = message.storedKey
    if (stored != null && (stored.sessionId != sessionId || stored.id != row.id)) return null
    if (row.sessionId != sessionId || !row.activeHandoffMessage() || !row.matches(message) ||
        ProcessWriteGate.restoring || ProcessWriteGate.generation != generation
    ) return null
    return ChatMessageHandoffSource(
        sourceSessionId = sessionId,
        sourceMessageId = row.id,
        sourceBranchKey = conversationTree.chatHandoffBranchKey(),
        sourceVariantGroupId = row.variantGroupId,
        sourceVariantIndex = row.variantIndex,
        sourceVariantCount = row.variantCount,
        sourceSeq = row.seq,
        sourceMessage = message,
        sourceVersion = row.handoffVersion(),
        sourceAssistantId = owner,
        generation = generation,
    )
}

internal suspend fun resolveChatMessageHandoffAssistant(
    store: ChatMessageHandoffStore,
    assistantId: String,
): AssistantEntity? {
    if (assistantId.isBlank()) return null
    return store.assistant(assistantId)?.takeIf { it.enabled }
}

internal fun ConversationTree.chatHandoffBranchKey(): String =
    displayMessages.joinToString(separator = "|") { message ->
        listOf(
            message.id.toString(),
            message.variantGroupId.orEmpty(),
            message.variantIndex.toString(),
            message.variantCount.toString(),
            message.parentMessageId.orEmpty(),
            message.seq.toString(),
        ).joinToString(separator = ":")
    }

private fun MessageEntity.matches(message: UIMessage): Boolean {
    if (role != message.role.name) return false
    if (createdAt != message.createdAt) return false
    if (seq != message.seq || variantIndex != message.variantIndex || variantCount != message.variantCount) return false
    if (commitSeq != message.commitSeq) return false
    if (variantGroupId != null && message.variantGroupId != null &&
        variantGroupId != message.variantGroupId
    ) return false
    if (parentMessageId != message.parentMessageId) return false
    if (parentGroupId != message.parentGroupId) return false
    return content == message.content ||
        MoodSkinParser.extract(content, moodSkin).second == message.content
}
