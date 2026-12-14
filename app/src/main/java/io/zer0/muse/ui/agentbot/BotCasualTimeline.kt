package io.zer0.muse.ui.agentbot

import io.zer0.muse.data.agentbot.AgentBotUiState.PublishedMessage
import io.zer0.muse.data.agentbot.AgentBotUiState.Role
import java.util.concurrent.TimeUnit

internal class BotCasualTimeline(
    val transcript: List<PublishedMessage>,
    includeAssociatedRow: (PublishedMessage) -> Boolean,
) {
    val messages: List<PublishedMessage>
    val incomingIds: Set<String>
    val gapTimestamps: Map<String, Long>
    val positions: Map<String, Int>

    init {
        val visible = mutableListOf<PublishedMessage>()
        val incoming = mutableSetOf<String>()
        val gaps = mutableMapOf<String, Long>()
        val indices = mutableMapOf<String, Int>()
        var previousTime = 0L
        for (message in transcript) {
            val hasContent = message.hasBotConversationContent()
            if (!hasContent && !includeAssociatedRow(message)) continue
            val time = message.createdAt
            if (previousTime > 0L && time >= previousTime && time - previousTime >= gapDuration) {
                gaps[message.messageId] = time
            }
            previousTime = time
            if (hasContent && message.role == Role.BOT) incoming += message.messageId
            indices[message.messageId] = visible.size
            visible += message
        }
        messages = visible
        incomingIds = incoming
        gapTimestamps = gaps
        positions = indices
    }

    private companion object {
        val gapDuration = TimeUnit.HOURS.toMillis(1)
    }
}

internal data class BotCasualUnread(
    val count: Int = 0,
    val firstId: String? = null,
)

internal class BotCasualUnreadTracker {
    private var previousIds: Set<String> = emptySet()
    private var highSequence = 0L
    private var highTime = 0L
    private var initialized = false
    private val unreadIds = mutableSetOf<String>()
    private var timeline: BotCasualTimeline? = null

    fun update(next: BotCasualTimeline, ready: Boolean) {
        if (!ready || timeline === next) return
        val previousTranscript = timeline?.transcript
        timeline = next
        unreadIds.retainAll(next.incomingIds)
        val messages = next.transcript
        if (messages === previousTranscript) return
        val lastOverlap = messages.indexOfLast { it.messageId in previousIds }
        val currentIds = hashSetOf<String>()
        var currentSequence = highSequence
        var currentTime = highTime
        messages.forEachIndexed { index, message ->
            val id = message.messageId
            if (initialized && id in next.incomingIds && id !in previousIds && isNew(message, index, lastOverlap)) {
                unreadIds += id
            }
            currentIds += id
            currentSequence = maxOf(currentSequence, message.seq)
            currentTime = maxOf(currentTime, message.createdAt)
        }
        previousIds = currentIds
        highSequence = currentSequence
        highTime = currentTime
        initialized = true
    }

    fun markVisible(ids: Set<String>) {
        unreadIds.removeAll(ids)
    }

    fun unread(): BotCasualUnread {
        val positions = timeline?.positions ?: return BotCasualUnread()
        val first = unreadIds.minByOrNull { positions.getValue(it) }
        return BotCasualUnread(unreadIds.size, first)
    }

    private fun isNew(message: PublishedMessage, index: Int, lastOverlap: Int): Boolean = when {
        message.seq > 0L && highSequence > 0L -> message.seq > highSequence
        message.createdAt > highTime -> true
        message.createdAt > 0L && message.createdAt == highTime -> lastOverlap >= 0 && index > lastOverlap
        else -> false
    }
}
