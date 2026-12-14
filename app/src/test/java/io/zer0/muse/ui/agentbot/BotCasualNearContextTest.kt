package io.zer0.muse.ui.agentbot

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.agentbot.BotCasualNearContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BotCasualNearContextTest {
    @Test
    fun usesStableVisibleEarlierTurnsAndProjectsOnlyPlainRolesAndText() {
        val user = UIMessage(role = MessageRole.USER, content = "I like rainy afternoons.")
        val reply = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "A quiet afternoon sounds lovely.",
            parentMessageId = user.id.toString(),
            reasoning = "Separate reasoning",
            mood = "Separate mood",
            citationUrls = listOf("https://example.invalid/source"),
        )
        val progress = UIMessage(role = MessageRole.ASSISTANT, content = "Task is in progress.", parentMessageId = user.id.toString())
        val unknown = UIMessage(role = MessageRole.ASSISTANT, content = "Unconfirmed text.")
        val secret = UIMessage(role = MessageRole.USER, content = "Password: dummy-value")
        val tool = UIMessage(role = MessageRole.TOOL, content = "Raw result")
        val hidden = UIMessage(role = MessageRole.USER, content = "Hidden draft")
        val request = UIMessage(role = MessageRole.USER, content = "What did I just say?")
        val future = UIMessage(role = MessageRole.USER, content = "Another message")
        val olderDuplicateQuestion = UIMessage(role = MessageRole.USER, content = request.content)
        val history = listOf(user, user, reply, progress, unknown, secret, tool, hidden, olderDuplicateQuestion, request, future)
        val visible = history.filter { it != hidden }.associate { it.id.toString() to it.content }
        val eligible = history.filter { it != progress && it != unknown }.mapTo(hashSetOf()) { it.id.toString() }

        val selected = BotCasualNearContext.select(history, visible, eligible, request.id.toString(), request.content, emptyList())

        assertEquals(listOf(user.content, reply.content), selected.map { it.content })
        assertEquals(listOf(MessageRole.USER, MessageRole.ASSISTANT), selected.map { it.role })
        assertNull(selected.last().reasoning)
        assertNull(selected.last().mood)
        assertNull(selected.last().parentMessageId)
        assertTrue(selected.last().citationUrls.isEmpty())
    }

    @Test
    fun missingAnchorOrChangedVisibleTextDoesNotSupplyStaleHistory() {
        val user = UIMessage(role = MessageRole.USER, content = "Original wording")
        val reply = UIMessage(role = MessageRole.ASSISTANT, content = "Previous answer", parentMessageId = user.id.toString())
        val request = UIMessage(role = MessageRole.USER, content = "Continue")
        val visible = mapOf(user.id.toString() to "Edited wording", reply.id.toString() to reply.content)
        val eligible = visible.keys
        val question = request.content

        assertTrue(
            BotCasualNearContext.select(listOf(user, reply), visible, eligible, request.id.toString(), question, emptyList()).isEmpty(),
        )
        assertTrue(
            BotCasualNearContext.select(
                listOf(user, reply, request),
                visible,
                eligible,
                request.id.toString(),
                question,
                emptyList(),
            ).isEmpty(),
        )
    }

    @Test
    fun adoptsOnlyABoundedSuffixOfShortMessages() {
        val older = List(10) { index -> UIMessage(role = MessageRole.USER, content = "A passing thought ($index)") }
        val request = UIMessage(role = MessageRole.USER, content = "What did I say earlier?")
        val visible = older.associate { it.id.toString() to it.content }
        val selected = BotCasualNearContext.select(
            older + request,
            visible,
            visible.keys,
            request.id.toString(),
            request.content,
            emptyList(),
        )

        assertEquals(older.takeLast(6).map { it.id }, selected.map { it.id })
    }
}
