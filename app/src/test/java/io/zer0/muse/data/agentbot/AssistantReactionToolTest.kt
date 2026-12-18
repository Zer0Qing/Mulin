package io.zer0.muse.data.agentbot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantReactionToolTest {
    @Test
    fun acceptsOneEmojiAndRejectsTargetsAuthorsAndFreeText() {
        assertEquals("❤️", AssistantReactionTool.parse("""{"emoji":"❤"}"""))
        assertEquals("🎉", AssistantReactionTool.parse("""{"emoji":"🎉"}"""))
        assertNull(AssistantReactionTool.parse("""{"emoji":"👏👏"}"""))
        assertNull(AssistantReactionTool.parse("""{"emoji":"well done"}"""))
        assertNull(AssistantReactionTool.parse("""{"emoji":1}"""))
        assertNull(AssistantReactionTool.parse("""{"emoji":"👍","target_message_id":"other-message"}"""))
        assertNull(AssistantReactionTool.parse("""{"emoji":"👍","assistant_id":"someone-else"}"""))
        assertNull(AssistantReactionTool.parse("""{"emoji":"""))
    }

    @Test
    fun stoppedOrTruncatedToolArgumentsCannotBecomeAReaction() {
        assertTrue(AssistantReactionTool.acceptsFinish("tool_calls"))
        assertTrue(AssistantReactionTool.acceptsFinish(null))
        assertFalse(AssistantReactionTool.acceptsFinish("MAX_TOKENS"))
        assertFalse(AssistantReactionTool.acceptsFinish("safety"))
    }

    @Test
    fun retriedDeliveryOfTheSameReactionDoesNotStack() {
        val first = AssistantReaction("question", BotAnnotationService.hashOf("Original"), "one", "👌").toAnnotation("session")
        val retried = AssistantReaction("question", BotAnnotationService.hashOf("Original"), "one", "👌").toAnnotation("session")
        // 同一会话、同一消息、同一助手的重试得到同一 id，持久化层 upsert 不会多出一条。
        assertEquals(first.id, retried.id)
        assertEquals(first.id, java.util.UUID.nameUUIDFromBytes("reaction:session:question:one".encodeToByteArray()).toString())
    }

    @Test
    fun onlyCurrentBotReactionsAppearOnTheBubble() {
        val first = AssistantReaction("question", BotAnnotationService.hashOf("Original"), "one", "👌").toAnnotation("session")
        val other = first.copy(id = "other", botId = "two")
        val obsolete = first.copy(id = "old", targetContentHash = BotAnnotationService.hashOf("Earlier"))
        val manual = first.copy(id = "user", actorType = BotAnnotationEntity.ACTOR_USER)
        val removed = first.copy(id = "removed", status = AnnotationStatus.REMOVED)
        val rows = listOf(first, obsolete, other, manual, removed, first)
        assertEquals(listOf(first, other), rows.visibleAssistantReactions("Original"))
        assertEquals(emptyList<BotAnnotationEntity>(), rows.visibleAssistantReactions("New version"))
    }
}
