package io.zer0.muse.data.agentbot

import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ToolCall
import io.zer0.ai.core.UIMessage
import io.zer0.common.ErrorCode
import io.zer0.common.toMessage
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentReplyCompletionTest {
    @Test
    fun preparationDropsReasoningAndPreservesTextRoles() {
        val context = listOf(
            UIMessage(role = MessageRole.SYSTEM, content = "Use direct answers."),
            UIMessage(
                role = MessageRole.ASSISTANT,
                content = "<think>draft marker</think>Previous answer.",
                reasoning = "opaque reasoning",
                thinkingSignature = "opaque signature",
                thinkingEncryptedContent = "opaque encrypted block",
            ),
            UIMessage(role = MessageRole.USER, content = "Continue."),
        )
        val prepared = AgentReplyCompletion.answerMessages(context)
        assertEquals(listOf(MessageRole.SYSTEM, MessageRole.SYSTEM, MessageRole.ASSISTANT, MessageRole.USER), prepared.map(UIMessage::role))
        assertEquals(context.first().content, prepared.first().content)
        assertEquals("Previous answer.", prepared[2].content)
        assertEquals("Continue.", prepared.last().content)
        assertTrue(prepared.none { it.reasoning != null || it.thinkingSignature != null || it.thinkingEncryptedContent != null })
    }

    @Test
    fun repeatEligibilityStopsOnAttachmentsAndPrivateContext() {
        val question = UIMessage(role = MessageRole.USER, content = "How many sides does a square have?")
        assertTrue(AgentReplyCompletion.isSafeContext(listOf(question)))
        assertFalse(AgentReplyCompletion.isSafeContext(listOf(question.copy(imageBase64List = listOf("AA==")))))
        assertFalse(AgentReplyCompletion.isSafeContext(listOf(question.copy(quotedContent = "A quote"))))
        assertFalse(AgentReplyCompletion.isSafeContext(listOf(question.copy(content = "Contact demo@example.test."))))
        assertFalse(AgentReplyCompletion.isSafeContext(listOf(question.copy(role = MessageRole.TOOL))))
    }

    @Test
    fun displayNeverExposesPrivateMarkupWhenMixedWithARealAnswer() {
        val body = "<analysis><think>marker</think>other marker</analysis>Visible answer."
        assertEquals("Visible answer.", AgentReplyCompletion.displayText(body))
        assertEquals("", AgentReplyCompletion.displayText("<draft>partial hidden output"))
        assertEquals("[draft](https://example.test)", AgentReplyCompletion.displayText("[draft](https://example.test)"))
        assertEquals("`[analysis]`", AgentReplyCompletion.displayText("`[analysis]`"))
        assertEquals("", AgentReplyCompletion.displayText("<analysis>hidden</analysis] still hidden"))
    }

    @Test
    fun onlyCompletedUserVisibleResultsAreAccepted() = runBlocking {
        val question = "What is two plus two?"
        val hidden = AgentReplyCompletion.readAnswer(
            flowOf(
                ChatStreamEvent.ReasoningDelta("draft"),
                ChatStreamEvent.ContentDelta("<think>draft</think>"),
                ChatStreamEvent.Done("stop"),
            ),
            question,
        )
        assertEquals(AgentReplyFailure.MISSING, hidden.failure)
        assertEquals("", hidden.text)
        val oneCharacter = AgentReplyCompletion.readAnswer(
            flowOf(ChatStreamEvent.ContentDelta("4"), ChatStreamEvent.Done("end_turn")),
            question,
        )
        assertEquals("4", oneCharacter.text)
        assertNull(oneCharacter.failure)
        val image = AgentReplyCompletion.readAnswer(
            flowOf(ChatStreamEvent.ImageDelta("iVBORw0KGgo="), ChatStreamEvent.Done("STOP")),
            "Please draw a shape.",
        )
        assertEquals(1, image.images.size)
        assertNull(image.failure)
        assertNull(AgentReplyCompletion.imageUrl(ChatStreamEvent.ImageDelta("YmFkIGltYWdl")))
        val early = AgentReplyCompletion.readAnswer(flowOf(ChatStreamEvent.ContentDelta("4")), question)
        assertEquals(AgentReplyFailure.INCOMPLETE, early.failure)
        val late = AgentReplyCompletion.readAnswer(flowOf(ChatStreamEvent.Done("stop"), ChatStreamEvent.ContentDelta("4")), question)
        assertEquals(AgentReplyFailure.INCOMPLETE, late.failure)
    }

    @Test
    fun errorsAndUnexpectedToolSignalsNeverTurnIntoSuccessfulAnswers() = runBlocking {
        val question = "What is two plus two?"
        val cases = listOf(
            ChatStreamEvent.Done("content_filter") to AgentReplyFailure.BLOCKED,
            ChatStreamEvent.Done("IMAGE_RECITATION") to AgentReplyFailure.BLOCKED,
            ChatStreamEvent.Error(ErrorCode.PERMISSION_DENIED.toMessage("safety")) to AgentReplyFailure.BLOCKED,
            ChatStreamEvent.Error(ErrorCode.PERMISSION_DENIED.toMessage()) to AgentReplyFailure.INCOMPLETE,
            ChatStreamEvent.Error("429 rate_limit") to AgentReplyFailure.RATE_LIMITED,
            ChatStreamEvent.StreamInterrupted("Connection lost") to AgentReplyFailure.INCOMPLETE,
            ChatStreamEvent.ToolCallDelta(0, name = "launch_mission") to AgentReplyFailure.INCOMPLETE,
            ChatStreamEvent.FallbackNotice("Provider restarted") to AgentReplyFailure.INCOMPLETE,
        )
        for ((event, expected) in cases) {
            val events = if (event is ChatStreamEvent.Done) {
                flowOf(ChatStreamEvent.ContentDelta("4"), event)
            } else {
                flowOf(ChatStreamEvent.ContentDelta("4"), event, ChatStreamEvent.Done("stop"))
            }
            val answer = AgentReplyCompletion.readAnswer(events, question)
            assertEquals(expected, answer.failure)
            assertEquals("", answer.text)
        }
    }

    @Test
    fun onlyMatchedCurrentTaskStatusCanReturnToTheAnswerRequest() {
        val query = ToolCall("call", AgentStreamCoordinator.TOOL_MISSION_STATUS, """{"task_id":"private-id"}""")
        val call = UIMessage(role = MessageRole.ASSISTANT, content = "", toolCalls = listOf(query))
        val result = UIMessage(
            role = MessageRole.TOOL,
            content = """{"task_id":"private-id","current_task_status":"QUEUED","goal":"private goal"}""",
            toolCallId = "call",
        )
        val followUp = AgentReplyCompletion.statusForFollowUp(listOf(call, result), listOf(result))
        assertEquals(AgentReplyCompletion.StatusFollowUp("private-id", "QUEUED"), followUp)
        assertNull(AgentReplyCompletion.statusForFollowUp(listOf(call, result), listOf(result.copy(toolCallId = "new"))))
        assertNull(AgentReplyCompletion.statusForFollowUp(listOf(call, result), emptyList()))
        val other = call.copy(toolCalls = listOf(query.copy(name = "write")))
        assertNull(AgentReplyCompletion.statusForFollowUp(listOf(other, result), listOf(result)))
        val stale = result.copy(content = """{"run_status":"SUCCEEDED"}""")
        assertNull(AgentReplyCompletion.statusForFollowUp(listOf(call, stale), listOf(stale)))
    }
}
