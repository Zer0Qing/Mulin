package io.zer0.muse.ui.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ToolCall
import io.zer0.ai.core.ToolCallInfo
import io.zer0.ai.core.UIMessage
import io.zer0.muse.chat.ToolRecoveryKey
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.chat.ConversationTree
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
import kotlin.uuid.Uuid

class MainChatReplyRecoveryTest {
    @Test
    fun metadataCannotClaimAnEmptyColdStartReplyOrTurnItIntoOrdinaryContinuation() {
        val question = UIMessage(role = MessageRole.USER, content = "Question")
        val questionId = question.id.toString()
        val reply = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "",
            parentGroupId = questionId,
            reasoningReceiptJson = MessageMarkers.markRestartInterrupted(
                null,
                false,
                null,
                "space",
                "assistant",
                questionId,
                "generation",
            ),
        )
        val metadata = UIMessage(role = MessageRole.ASSISTANT, content = "")
        val tails = listOf(
            metadata.copy(citationUrls = listOf("https://example.invalid/source")),
            metadata.copy(favorite = true),
            metadata.copy(reaction = "👍"),
            metadata.copy(translations = mapOf("zh" to "译文")),
            metadata.copy(quotedContent = "Old quote"),
            metadata.copy(thinkingSignature = "signature", thinkingEncryptedContent = "private field"),
            metadata.copy(reasoning = "Hidden thought"),
            metadata.copy(mood = "Hidden mood", moodSkin = "skin"),
            metadata.copy(reflection = "Hidden reflection"),
        )
        val preferences = ChatPreferences(showReasoning = false, showMoodBlock = false, showReflectionBlock = false)
        for (tail in tails) {
            val messages = listOf(question, reply, tail)
            assertEquals(reply, latestActionableAssistantReply(messages, preferences))
            assertEquals(reply, restartRecoveryTarget(messages, preferences)?.reply)
        }
        val interrupted = reply.copy(content = MessageMarkers.INTERRUPTED)
        assertNull(continuationReply(interrupted))
        assertNull(replyContinuationAction(false, interrupted))
        assertTrue(isRestartContinueCommand("继续"))
        assertTrue(isRestartContinueCommand("请继续"))
        val history = listOf(question, reply)
        assertNull(restartRecoveryTarget(history + metadata.copy(content = "New reply"), preferences))
        assertNull(restartRecoveryTarget(history + metadata.copy(reasoning = "Visible thought"), ChatPreferences()))
        assertNull(restartRecoveryTarget(history + question.copy(id = Uuid.random()), preferences))
    }

    @Test
    fun failedToolWithAnOlderGenerationCannotAuthorizeColdStartRecovery() {
        val question = UIMessage(role = MessageRole.USER, content = "Question")
        val questionId = question.id.toString()
        val reply = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "Partial",
            parentGroupId = questionId,
            reasoningReceiptJson = MessageMarkers.markRestartInterrupted(
                null,
                true,
                "call",
                "space",
                "assistant",
                questionId,
                "current",
            ),
        )
        val failedTool = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "",
            parentGroupId = questionId,
            toolCallInfo = ToolCallInfo("fixture_tool", "{}", "Failed", false),
        )
        val preferences = ChatPreferences(showToolCallDetails = false)
        assertEquals(failedTool, latestActionableAssistantReply(listOf(question, reply, failedTool), preferences))
        val target = requireNotNull(restartRecoveryTarget(listOf(question, reply, failedTool), preferences))
        val old = ChatToolRecoverySummary(
            ToolRecoveryKey("turn", "old", null),
            reply.id.toString(),
            questionId,
            1,
            1,
            0,
            false,
            setOf("call"),
        )
        val current = old.copy(key = ToolRecoveryKey("turn", "current", null))
        assertEquals(RestartRecoveryDecision.VerifyResult, target.recoveryDecision(listOf(old)))
        assertEquals(RestartRecoveryDecision.VerifyResult, target.recoveryDecision(listOf(old, current)))
        assertEquals(RestartRecoveryDecision.Continue(current.key), target.recoveryDecision(listOf(current)))
    }

    @Test
    fun ordinaryInterruptedReplyRetriesItsOwnBranchAfterAReferenceTail() {
        val question = UIMessage(role = MessageRole.USER, content = "Question", createdAt = 1)
        val reply = UIMessage(
            role = MessageRole.ASSISTANT,
            content = MessageMarkers.INTERRUPTED,
            createdAt = 2,
            parentGroupId = question.id.toString(),
        )
        val tail = reply.copy(
            id = Uuid.random(),
            content = "",
            createdAt = 3,
            citationUrls = listOf("https://example.invalid/source"),
        )
        val tree = ConversationTree.build(listOf(question, reply, tail))
        val latest = requireNotNull(latestActionableAssistantReply(tree.displayMessages, ChatPreferences()))
        assertEquals(reply.id, latest.id)
        assertNull(restartRecoveryTarget(tree.displayMessages))
        assertEquals(ReplyContinuationAction.COMPLETE_BODY, replyContinuationAction(false, latest))
        val retry = tree.retrySelectedAssistant(latest.id)
        val newReply = requireNotNull(retry.newMessage)
        assertEquals(reply.id.toString(), newReply.variantGroupId)
        assertTrue(retry.tree.allFlatMessages.any { it.id == reply.id && it.content == reply.content })
        assertTrue(retry.tree.allFlatMessages.any { it.id == tail.id && it.citationUrls == tail.citationUrls })
        assertNull(retry.tree.retrySelectedAssistant(latest.id).newMessage)
    }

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
