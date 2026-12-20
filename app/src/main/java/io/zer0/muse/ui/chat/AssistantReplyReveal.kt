package io.zer0.muse.ui.chat

internal data class AssistantReplyReveal(val messageId: String, val startedAtMs: Long?)

/** Observes publication in this screen visit so history and newly opened chats cannot replay. */
internal data class AssistantReplyRevealState(
    private val running: Boolean,
    private val lastReplyId: String?,
    private val turn: PendingReply? = null,
    private val turnKey: String? = null,
    val reveal: AssistantReplyReveal? = null,
) {
    internal data class PendingReply(
        val baselineId: String?,
        val streamedId: String?,
        val endedAtMs: Long? = null,
        val sawBody: Boolean = false,
    )

    fun update(
        nowMs: Long,
        running: Boolean,
        latestReplyId: String?,
        streamedId: String?,
        canPublish: Boolean,
        cancelled: Boolean,
        turnKey: String? = null,
        reducedMotion: Boolean = false,
        hasStreamingBody: Boolean = false,
    ): AssistantReplyRevealState {
        if (cancelled) return AssistantReplyRevealState(running, latestReplyId, turnKey = turnKey)
        val startingTurn = running && (!this.running || this.turnKey != turnKey)
        val previous = turn?.takeUnless { it.endedAtMs != null && nowMs - it.endedAtMs > PUBLICATION_GRACE_MS }
        val closingTurnId = latestReplyId?.takeIf { startingTurn && canPublish && previous?.ownsNewReply(it) == true }
        val pending = when {
            startingTurn -> PendingReply(closingTurnId ?: lastReplyId, streamedId, sawBody = hasStreamingBody)
            running -> previous?.copy(
                streamedId = streamedId ?: previous.streamedId,
                sawBody = previous.sawBody || hasStreamingBody,
            )
            this.running -> previous?.copy(endedAtMs = nowMs)
            else -> previous
        }
        val publishedId = latestReplyId?.takeIf { canPublish && pending?.ownsNewReply(it) == true }
        val revealId = closingTurnId ?: publishedId
        val visibleReply = if (revealId != null) {
            val published = if (closingTurnId != null) previous else pending
            AssistantReplyReveal(revealId, nowMs.takeUnless { published?.sawBody == true })
        } else {
            reveal?.takeIf { it.messageId == latestReplyId && !startingTurn }
        }
        return AssistantReplyRevealState(
            running = running,
            lastReplyId = latestReplyId,
            turn = pending.takeIf { publishedId == null },
            turnKey = turnKey,
            reveal = if (reducedMotion) visibleReply?.copy(startedAtMs = null) else visibleReply,
        )
    }

    private fun PendingReply.ownsNewReply(replyId: String): Boolean = replyId != baselineId || replyId == streamedId
}

private const val PUBLICATION_GRACE_MS = 2_000L

internal fun visibleReplyParts(partCount: Int, cadenceMs: Int, elapsedMs: Long): Int =
    (elapsedMs.coerceAtLeast(0L) / cadenceMs.coerceAtLeast(1) + 1).coerceAtMost(partCount.toLong()).toInt()
