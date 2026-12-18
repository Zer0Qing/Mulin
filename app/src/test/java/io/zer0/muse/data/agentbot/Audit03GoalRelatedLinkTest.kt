package io.zer0.muse.data.agentbot

import io.zer0.common.AppJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Audit03GoalRelatedLinkTest {

    @Test
    fun `original message opens only when readable permitted and version still matches`() {
        val link = BotGoalRelatedLink(
            sessionId = "session-a",
            messageId = "message-a",
            label = "linked",
            readable = true,
            assistantId = "bot-a",
            spaceId = "space-a",
            version = "v1",
            userLinked = true,
        )
        assertTrue(link.isOpenable(permitted = true, currentVersion = "v1"))
        assertFalse(link.isOpenable(permitted = false, currentVersion = "v1"))
        assertFalse(link.isOpenable(permitted = true, currentVersion = "v2"))
        assertFalse(link.isOpenable(permitted = true, currentVersion = null))
        assertFalse(link.copy(readable = false).isOpenable(permitted = true, currentVersion = "v1"))
        assertFalse(link.copy(version = "").isOpenable(permitted = true, currentVersion = "v1"))
    }

    @Test
    fun `related links from two chats merge without dropping either and dedupe same message`() {
        val first = BotGoalRelatedLink("chat-a", "msg-a", "linked", readable = true, assistantId = "bot-a", spaceId = "space", version = "v1", userLinked = true)
        val second = BotGoalRelatedLink("chat-b", "msg-b", "linked", readable = true, assistantId = "bot-a", spaceId = "space", version = "v1", userLinked = true)
        val duplicate = first.copy(label = "other")
        val blank = first.copy(messageId = "")
        assertEquals(listOf(first, second), mergeGoalRelatedLinks(listOf(first, second, duplicate, blank)))
    }

    @Test
    fun `related record round trips with link source and version`() {
        val record = BotGoalRelatedRecord(
            sessionId = "chat-1",
            messageId = "msg-1",
            assistantId = "bot-a",
            spaceId = "space-a",
            version = "v1",
        )
        val encoded = AppJson.encodeToString(BotGoalRelatedRecord.serializer(), record)
        assertEquals(record, AppJson.decodeFromString(BotGoalRelatedRecord.serializer(), encoded))
    }
}
