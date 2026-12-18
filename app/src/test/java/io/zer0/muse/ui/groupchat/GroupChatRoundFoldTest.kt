package io.zer0.muse.ui.groupchat

import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupChatRoundFoldTest {
    @Test
    fun foldsOnlyConsecutivePublicRepliesFromTheSameDay() {
        val messages = (1..14).map(::reply).toMutableList()
        messages[4] = messages[4].copy(whisperTargetId = "recipient")
        messages[9] = messages[9].copy(replyToId = "source")
        messages[12] = messages[12].copy(timestamp = 259_200_000L)
        messages[13] = messages[13].copy(timestamp = 259_200_001L)

        val folds = groupRoundFolds(messages, emptySet())

        assertEquals(setOf(2, 7), folds.byHiddenIndex.keys)
        assertEquals(setOf(1, 6), folds.byAnchor.keys)
        assertTrue(folds.byAnchor.values.all { it.hiddenCount == 1 })
    }

    @Test
    fun expansionSurvivesLoadingAnEarlierPartAndDeletingTheFormerFirstReply() {
        val recent = (3..7).map(::reply)
        val collapsed = groupRoundFolds(recent, emptySet())
        val expandedIds = collapsed.byAnchor.getValue(1).messageIds.toSet()
        val updated = listOf(reply(1), reply(2)) + recent.drop(1)

        val expanded = groupRoundFolds(updated, expandedIds)

        assertEquals(updated.map { it.id }, expanded.byAnchor.getValue(1).messageIds)
        assertTrue(expanded.byAnchor.getValue(1).expanded)
        assertTrue(expanded.byHiddenIndex.isEmpty())
        assertEquals(setOf(2, 3, 4), groupRoundFolds(updated, emptySet()).byHiddenIndex.keys)
    }

    private fun reply(index: Int) = GroupChatMessageEntity(
        id = "reply-$index",
        chatId = "group",
        senderType = "assistant",
        senderId = "assistant",
        senderName = "Assistant",
        body = "Reply $index",
        timestamp = index.toLong(),
    )
}
