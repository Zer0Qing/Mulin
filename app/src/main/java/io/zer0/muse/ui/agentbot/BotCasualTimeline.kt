package io.zer0.muse.ui.agentbot

import io.zer0.muse.data.agentbot.AgentBotUiState.PublishedMessage
import io.zer0.muse.data.agentbot.AgentBotUiState.Role
import io.zer0.muse.data.agentbot.BotCasualSegments
import java.util.concurrent.TimeUnit

internal class BotCasualTimeline(
    val transcript: List<PublishedMessage>,
    includeAssociatedRow: (PublishedMessage) -> Boolean,
) {
    val messages: List<PublishedMessage>
    val incomingIds: Set<String>
    val gapTimestamps: Map<String, Long>
    val positions: Map<String, Int>
    val earlierQuestions: Map<String, String>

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
        earlierQuestions = buildMap {
            var firstQuestion: String? = null
            var count = 0
            var lastTime = 0L
            for (row in visible) {
                if (row.text.isBlank()) continue
                if (row.role == Role.USER) {
                    if (count >= BotCasualSegments.WATERMARK || BotCasualSegments.afterSilence(lastTime, row.createdAt)) {
                        firstQuestion?.let { put(row.messageId, it) }
                        count = 0
                        firstQuestion = null
                    }
                    if (firstQuestion == null) firstQuestion = row.messageId
                }
                if (firstQuestion != null) count++
                lastTime = row.createdAt
            }
        }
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

    /** 记录当前未读快照，供会话隐藏后重新进入时恢复。 */
    internal fun snapshot(): BotCasualUnreadSnapshot = BotCasualUnreadSnapshot(
        unreadIds = unreadIds.toSet(),
        previousIds = previousIds,
        highSequence = highSequence,
        highTime = highTime,
        initialized = initialized,
        timeline = timeline,
    )

    internal fun restore(snapshot: BotCasualUnreadSnapshot) {
        unreadIds.clear()
        unreadIds += snapshot.unreadIds
        previousIds = snapshot.previousIds
        highSequence = snapshot.highSequence
        highTime = snapshot.highTime
        initialized = snapshot.initialized
        timeline = snapshot.timeline
    }
}

internal data class BotCasualUnreadSnapshot(
    val unreadIds: Set<String> = emptySet(),
    val previousIds: Set<String> = emptySet(),
    val highSequence: Long = 0L,
    val highTime: Long = 0L,
    val initialized: Boolean = false,
    val timeline: BotCasualTimeline? = null,
)

/**
 * 进程内按会话（助手 + 会话 + 空间）保留未读快照：
 * 隐藏入口再打开、切换到另一助手再回来时，未读仍归原助手，不会丢也不会串。
 */
internal object BotCasualUnreadMemory {
    private val snapshots = LinkedHashMap<String, BotCasualUnreadSnapshot>()

    @Synchronized
    fun trackerFor(conversationId: String): BotCasualUnreadTracker = BotCasualUnreadTracker().also { tracker ->
        snapshots[conversationId]?.let(tracker::restore)
    }

    @Synchronized
    fun remember(conversationId: String, tracker: BotCasualUnreadTracker) {
        snapshots[conversationId] = tracker.snapshot()
    }

    @Synchronized
    fun clear(conversationId: String) {
        snapshots.remove(conversationId)
    }
}
