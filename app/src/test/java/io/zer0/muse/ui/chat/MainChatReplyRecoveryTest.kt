package io.zer0.muse.ui.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ToolCall
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.session.MessageMarkers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MainChatReplyRecoveryTest {
    @Test
    fun successfulTerminalStopsAndValidatedReactionsAllowRecovery() {
        assertTrue(acceptsReplyRecoveryStop(true, "STOP", false))
        assertTrue(acceptsReplyRecoveryStop(true, "end_turn", false))
        assertTrue(acceptsReplyRecoveryStop(true, "completed", false))
        assertTrue(acceptsReplyRecoveryStop(true, "tool_calls", true))
        assertTrue(acceptsReplyRecoveryStop(true, "tool_use", true))
        assertFalse(acceptsReplyRecoveryStop(true, "tool_calls", false))
        listOf("length", "safety", "refusal", "content_filter", "cancelled", "incomplete", null).forEach {
            assertFalse(acceptsReplyRecoveryStop(true, it, true))
        }
        assertFalse(acceptsReplyRecoveryStop(false, "stop", false))
    }

    @Test
    fun terminalOnlyChecksMeaningfulVisibleOutput() {
        val question = "What is the result?"
        listOf("", " \n\t", "\u200B\u200D", "👍", "<think>fixture</think>", "<mood>fixture</mood>").forEach {
            assertTrue(mainChatNeedsVisibleReply(it, question))
        }
        assertTrue(mainChatNeedsVisibleReply("", question, hasReaction = true))
        assertFalse(mainChatNeedsVisibleReply("No.", question))
        assertFalse(mainChatNeedsVisibleReply("", question, hasVisiblePayload = true))
        assertFalse(mainChatNeedsVisibleReply("👍", "Reply with one emoji only."))
    }

    @Test
    fun aFailureConsumesTheOnlyAttemptAndAnObsoleteTargetGetsNoAnswer() = runBlocking {
        val recovery = MainChatReplyRecovery()
        var current = true
        var requests = 0
        assertNull(MainChatReplyRecovery().supplement(true, { false }) { ++requests })
        assertNull(recovery.supplement(false, { current }) { ++requests })
        assertNull(
            recovery.supplement(true, { current }) {
                ++requests
                current = false
                "late answer"
            },
        )
        current = true
        assertNull(recovery.supplement(true, { current }) { ++requests })
        assertEquals(1, requests)
    }

    @Test
    fun cancellationPropagatesAndDoesNotAllowAnotherAttempt() = runBlocking {
        val recovery = MainChatReplyRecovery()
        val attempted = runCatching {
            recovery.supplement<Nothing>(true, { true }) { throw CancellationException("fixture") }
        }
        assertTrue(attempted.exceptionOrNull() is CancellationException)
        assertNull(recovery.supplement(true, { true }) { "second attempt" })
    }

    @Test
    fun cancelledRequestCannotReturnALateAnswerEvenIfTheSourceStillMatches() = runBlocking {
        val recovery = MainChatReplyRecovery()
        var published: String? = null
        launch {
            published = recovery.supplement(true, { true }) {
                cancel()
                "late answer"
            }
        }.join()
        assertNull(published)
        assertNull(recovery.supplement(true, { true }) { "second attempt" })
    }

    @Test
    fun recoveryReusesMessageAndReceiptIdsAndRemovesPrivateReasoningFields() {
        val user = UIMessage(role = MessageRole.USER, content = "Fixture question", imageBase64List = listOf("AA=="))
        val call = ToolCall("fixture-call", "fixture_tool", """{ "item": 1 }""")
        val toolRound = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "<think>fixture</think>",
            reasoning = "fixture",
            mood = "fixture",
            toolCalls = listOf(call),
        )
        val receipt = UIMessage(role = MessageRole.TOOL, content = "Fixture receipt", toolCallId = call.id)
        val earlier = UIMessage(role = MessageRole.ASSISTANT, content = MessageMarkers.NO_VISIBLE_REPLY, reasoning = "fixture")
        val history = listOf(earlier, user, toolRound, receipt).forVisibleReplyRecovery(false).orEmpty()
        assertEquals(listOf(user.id, toolRound.id, receipt.id), history.map { it.id })
        assertEquals(user, history.first())
        assertEquals(listOf(call), history[1].toolCalls)
        assertEquals("", history[1].content)
        assertNull(history[1].reasoning)
        assertNull(history[1].mood)
        assertEquals(receipt, history.last())
        assertNull(listOf(toolRound, receipt).forVisibleReplyRecovery(true))
        assertNull(listOf(toolRound.copy(thinkingSignature = "fixture"), receipt).forVisibleReplyRecovery(false))
    }

    @Test
    fun sensitiveReceiptsBlockAutomaticRecovery() {
        val call = ToolCall("fixture-call", "clipboard_read", "{}")
        val history = listOf(
            UIMessage(role = MessageRole.ASSISTANT, content = "", toolCalls = listOf(call)),
            UIMessage(role = MessageRole.TOOL, content = "Fixture receipt", toolCallId = call.id),
        )
        assertNull(history.forVisibleReplyRecovery(false))
    }

    @Test
    fun nestedDraftWithoutVisibleBodyAndHiddenFragmentsAreRemovedFromRecoveryHistory() {
        val original = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "<think><analysis>fixture</analysis> more</think><!-- note -->Visible.",
        )
        assertEquals("Visible.", listOf(original).forVisibleReplyRecovery(false)?.single()?.content)
        assertEquals(emptyList<UIMessage>(), listOf(original.copy(content = "[draft]fixture")).forVisibleReplyRecovery(false))
    }

    @Test
    fun missingTextStateOffersContinuationOnTheSameReply() {
        val reply = UIMessage(role = MessageRole.ASSISTANT, content = MessageMarkers.NO_VISIBLE_REPLY)
        assertTrue(MessageMarkers.isMissingVisibleReply(reply.content))
        assertEquals("", MessageMarkers.continuationPrefix(reply.content))
        assertEquals("No reply text arrived.", MessageMarkers.localize(reply.content, "", "", "No reply text arrived."))
    }

    @Test
    fun interruptionCanSupplementOnlyMissingTextAndHonorsSilenceAndVisibleResults() {
        assertTrue(mainChatNeedsBodyAfterStop("", "报告", streamInterrupted = true, hasCompletedToolResults = true))
        assertTrue(mainChatNeedsBodyAfterStop("<think>draft</think>", "报告", streamInterrupted = true))
        assertTrue(mainChatNeedsBodyAfterStop("👍", "报告", streamInterrupted = true))
        assertFalse(mainChatNeedsBodyAfterStop("好", "报告", streamInterrupted = true))
        assertFalse(mainChatNeedsBodyAfterStop("", "不用回复我", streamInterrupted = true))
        assertFalse(mainChatNeedsBodyAfterStop("", "报告", hasVisiblePayload = true, streamInterrupted = true))
    }
}
