package io.zer0.muse.ui.agentbot

import io.zer0.muse.data.agentbot.AgentBotUiState.PublishedMessage
import io.zer0.muse.data.agentbot.AgentBotUiState.Role
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.TimeUnit

class BotCasualTimelineTest {
    @Test
    fun `first display and prepended history do not create unread messages`() {
        val tracker = BotCasualUnreadTracker()
        val recent = message("recent", 3)
        tracker.update(timeline(recent), ready = true)
        tracker.update(timeline(message("older", 1), message("old", 2), recent), ready = true)

        assertEquals(BotCasualUnread(), tracker.unread())
    }

    @Test
    fun `an empty conversation starts counting only after the scope is ready`() {
        val tracker = BotCasualUnreadTracker()
        tracker.update(timeline(), ready = false)
        tracker.update(timeline(message("restored", 1)), ready = true)
        assertEquals(BotCasualUnread(), tracker.unread())

        val emptyConversation = BotCasualUnreadTracker()
        emptyConversation.update(timeline(), ready = true)
        emptyConversation.update(timeline(message("first", 1)), ready = true)
        assertEquals(BotCasualUnread(1, "first"), emptyConversation.unread())
    }

    @Test
    fun `visible rows acknowledge only their own IDs and local sends do not count`() {
        val tracker = BotCasualUnreadTracker()
        val old = message("old", 1)
        tracker.update(timeline(old), ready = true)
        tracker.update(timeline(old, message("reply", 2), message("sent", 3, Role.USER), message("progress", 4)), ready = true)
        assertEquals(BotCasualUnread(2, "reply"), tracker.unread())

        tracker.markVisible(setOf("sent", "progress"))
        assertEquals(BotCasualUnread(1, "reply"), tracker.unread())

        tracker.markVisible(setOf("reply"))
        assertEquals(BotCasualUnread(), tracker.unread())
    }

    @Test
    fun `reconciliation keeps the same message unread once and drops deleted targets`() {
        val tracker = BotCasualUnreadTracker()
        val old = message("old", 8, time = 80)
        val reply = message("reply", 0, time = 90)
        val progress = message("progress", 10, time = 95)
        tracker.update(timeline(old), ready = true)
        tracker.update(timeline(old, reply), ready = true)
        tracker.update(timeline(old, reply.copy(seq = 9), progress), ready = true)
        assertEquals(BotCasualUnread(2, "reply"), tracker.unread())

        tracker.update(timeline(old, progress), ready = true)
        assertEquals(BotCasualUnread(1, "progress"), tracker.unread())
    }

    @Test
    fun `storage order detects new delivery under a wall clock change`() {
        val tracker = BotCasualUnreadTracker()
        val old = message("old", 1, time = 100)
        val delivery = message("delivery", 2, time = 90)
        tracker.update(timeline(old), ready = true)
        tracker.update(timeline(delivery, old), ready = true)

        assertEquals(BotCasualUnread(1, "delivery"), tracker.unread())
    }

    @Test
    fun `a gap is attached to its message without shifting any message position`() {
        val hour = TimeUnit.HOURS.toMillis(1)
        val start = message("start", 1, time = 1L)
        val close = message("close", 2, time = hour)
        val later = message("later", 3, time = hour * 2)
        val previousClock = message("clock-change", 4, time = hour)
        val timeline = timeline(start, close, later, previousClock)

        assertEquals(mapOf("later" to later.createdAt), timeline.gapTimestamps)
        assertEquals(mapOf("start" to 0, "close" to 1, "later" to 2, "clock-change" to 3), timeline.positions)
    }

    @Test
    fun `an anchored action with no published body keeps a position but is not a new message`() {
        val tracker = BotCasualUnreadTracker()
        val old = message("old", 1)
        val anchor = message("anchor", 2).copy(text = "")
        tracker.update(timeline(old), ready = true)
        val timeline = BotCasualTimeline(listOf(old, anchor)) { it.messageId == "anchor" }
        tracker.update(timeline, ready = true)

        assertEquals(1, timeline.positions.getValue("anchor"))
        assertEquals(BotCasualUnread(), tracker.unread())
    }

    @Test
    fun `unread snapshot survives hiding and switching assistants`() {
        val memory = BotCasualUnreadMemory
        memory.clear("a:s:1")
        memory.clear("b:t:1")
        val first = memory.trackerFor("a:s:1")
        val old = message("old", 1)
        first.update(timeline(old), ready = true)
        first.update(timeline(old, message("reply", 2)), ready = true)
        memory.remember("a:s:1", first)
        val other = memory.trackerFor("b:t:1")
        other.update(timeline(message("other", 1)), ready = true)
        other.update(timeline(message("other", 1), message("other-reply", 2)), ready = true)
        memory.remember("b:t:1", other)

        val reopened = memory.trackerFor("a:s:1")
        assertEquals(BotCasualUnread(1, "reply"), reopened.unread())
        val otherReopened = memory.trackerFor("b:t:1")
        assertEquals(BotCasualUnread(1, "other-reply"), otherReopened.unread())
    }

    private fun timeline(vararg rows: PublishedMessage) = BotCasualTimeline(rows.toList()) { false }

    private fun message(id: String, seq: Long, role: Role = Role.BOT, time: Long = seq) =
        PublishedMessage(messageId = id, role = role, text = "Message", createdAt = time, seq = seq)
}
