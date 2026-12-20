package io.zer0.muse.data.agentbot

/** A new instance is issued for each attempt, including retries of the same input revision. */
class ForegroundReplyOwner internal constructor(
    val turn: AgentTurnIdentity,
    val binding: Long,
    val storage: Long,
) {
    // Both delivery paths use this attempt, even when the user retries the same question.
    internal val publicationId = java.util.UUID.randomUUID().toString()

    @Volatile
    internal var stoppedMessageId: String? = null

    internal fun matches(
        assistantId: String,
        sessionId: String,
        scopeGeneration: Long,
        storageGeneration: Long,
    ) = turn.assistantId == assistantId && turn.sessionId == sessionId &&
        binding == scopeGeneration && storage == storageGeneration

    internal fun owns(active: ForegroundReplyOwner?, identity: AgentTurnIdentity?) =
        this === active && turn === identity
}
