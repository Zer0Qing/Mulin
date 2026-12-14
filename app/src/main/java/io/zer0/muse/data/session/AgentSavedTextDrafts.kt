package io.zer0.muse.data.session

import io.zer0.common.AppJson
import io.zer0.muse.ui.chat.SavedTextBubble
import kotlinx.serialization.builtins.ListSerializer

internal data class AgentTextDraftClaim(
    val botId: String,
    val generation: Long,
    val items: List<SavedTextBubble>,
)

internal const val AGENT_TEXT_DRAFT_PREFIX = "agent-drafts/"

internal fun agentTextDraftRowId(sessionId: String): String = AGENT_TEXT_DRAFT_PREFIX + sessionId

internal fun agentTextDraftRow(sessionId: String, items: List<SavedTextBubble>) = MessageOutboxEntity(
    id = agentTextDraftRowId(sessionId),
    sessionId = sessionId,
    text = "",
    userMessageId = "",
    assistantMessageId = "",
    createdAt = System.currentTimeMillis(),
    payloadJson = AppJson.encodeToString(ListSerializer(SavedTextBubble.serializer()), items),
    queueOrder = Long.MIN_VALUE,
)

internal fun MessageOutboxEntity?.agentTextDraftItems(sessionId: String): List<SavedTextBubble> {
    if (this == null) return emptyList()
    check(this.sessionId == sessionId && id == agentTextDraftRowId(sessionId) && queueOrder == Long.MIN_VALUE)
    return AppJson.decodeFromString(ListSerializer(SavedTextBubble.serializer()), checkNotNull(payloadJson))
}
