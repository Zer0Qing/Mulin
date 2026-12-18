package io.zer0.muse.ui.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.chat.ToolRecoveryKey
import io.zer0.muse.data.session.MessageOutboxEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class ChatRecoveryPolicyTest {
    private val question = UIMessage(role = MessageRole.USER, content = "question")
    private val state = ChatUiState().copy(currentSessionId = "a")

    @Test
    fun unrelatedErrorsNeverAcquireTheRetryActionOfAnotherError() {
        val target = ChatRetryTarget("a", question.id, Uuid.random())
        val failure = ChatError(type = ChatErrorType.UNKNOWN, message = "generation", retryTarget = target)
        val edited = state.copy(streamState = state.streamState.copy(failedEditedQuestionId = question.id))
        val later = Uuid.random()
        assertEquals(target, failure.availableRetry(edited, later))
        assertNull(failure.availableRetry(state, later))
        assertNull(ChatError(type = ChatErrorType.UNKNOWN, message = "recording").availableRetry(edited, later))
        assertNull(ChatError(type = ChatErrorType.NETWORK, message = "history").availableRetry(edited, later))
        assertNull(failure.copy(isRecoverable = false).availableRetry(edited, later))
        assertNull(failure.copy(type = ChatErrorType.API_KEY).availableRetry(edited, later))
    }

    @Test
    fun retryCannotMoveToAnotherQuestionOrConversation() {
        val target = ChatRetryTarget("a", question.id)
        val error = ChatError(type = ChatErrorType.NETWORK, message = "failed", retryTarget = target)
        assertEquals(target, error.availableRetry(state, question.id))
        assertNull(error.availableRetry(state, Uuid.random()))
        assertNull(error.availableRetry(state.copy(currentSessionId = "b"), question.id))
        assertNull(error.availableRetry(state.copy(isAgentMode = true, agentSessionId = "b"), question.id))
        assertNull(error.availableRetry(state.copy(isSwitchingSession = true), question.id))
        assertNull(error.availableRetry(state.copy(isStreaming = true), question.id))
        assertNull(error.copy(type = ChatErrorType.RateLimit).availableRetry(state, question.id))
        val unanswered = target.copy(failedReplyId = Uuid.random(), unansweredRateLimit = true)
        val rateLimit = error.copy(type = ChatErrorType.RateLimit, retryTarget = unanswered)
        assertEquals(unanswered, rateLimit.availableRetry(state, question.id))
        assertNull(rateLimit.availableRetry(state, Uuid.random()))
        assertNull(error.copy(type = ChatErrorType.TOOL_ERROR).availableRetry(state, question.id))
    }

    @Test
    fun bannerOffersRetryOnlyForTheFailedQuestionWithoutBlockingToolRecovery() {
        val target = ChatRetryTarget("a", question.id, failedReplyId = Uuid.random())
        val error = ChatError(type = ChatErrorType.NETWORK, message = "failed", retryTarget = target)
        val recovery = ChatToolRecoverySummary(
            key = ToolRecoveryKey("turn", null, null),
            assistantId = Uuid.random().toString(),
            questionId = question.id.toString(),
            recordCount = 1,
            savedResults = 0,
            unknownResults = 1,
            pendingInstall = false,
        )
        fun withRecovery(batch: ChatToolRecoverySummary) =
            state.copy(streamState = state.streamState.copy(toolRecovery = listOf(batch)))

        assertEquals(target, error.availableBannerRetry(state, question.id))
        assertNull(error.availableBannerRetry(state, Uuid.random()))
        assertNull(error.availableBannerRetry(state.copy(currentSessionId = "b"), question.id))
        assertNull(error.availableBannerRetry(withRecovery(recovery), question.id))
        assertEquals(target, error.availableBannerRetry(withRecovery(recovery.copy(questionId = "other")), question.id))
        val unfinishedReply = recovery.copy(unknownResults = 0, assistantId = target.failedReplyId.toString())
        assertNull(error.availableBannerRetry(withRecovery(unfinishedReply), question.id))
    }

    @Test
    fun deletionClearsOnlyTheRemovedSourcesAndRestoresTheTypedDraft() {
        val reply = UIMessage(role = MessageRole.ASSISTANT, content = "answer")
        val before = state.copy(
            replyingTo = reply, replyQuoteOverride = "quote",
            sendQueue = listOf(
                PendingMessage("queued", sessionId = "a", replySource = reply, replyOverride = "quote"),
                PendingMessage("other", sessionId = "b", replySource = reply),
            ),
            pinnedMessageId = question.id, pinnedMessageContent = question.content,
            input = question.content, inputHistory = listOf(question.content, "keep"),
            inputHistoryIndex = 0, inputHistoryDraft = "draft",
        )
        val single = before.afterMessageRemoval(setOf(reply.id), emptySet(), false)
        assertNull(single.replyingTo)
        assertNull(single.replyQuoteOverride)
        assertNull(single.sendQueue.first().replySource)
        assertNull(single.sendQueue.first().replyOverride)
        assertEquals("queued", single.sendQueue.first().outgoingText())
        assertEquals(reply, single.sendQueue.last().replySource)
        assertEquals(question.id, single.pinnedMessageId)
        val batch = before.afterMessageRemoval(setOf(question.id, reply.id), setOf(question.content), false)
        assertNull(batch.pinnedMessageId)
        assertNull(batch.pinnedMessageContent)
        assertNull(batch.replyingTo)
        assertEquals(listOf("keep"), batch.inputHistory)
        assertEquals("draft", batch.input)
        assertNull(batch.inputHistoryIndex)
        val untouched = before.afterMessageRemoval(setOf(Uuid.random()), emptySet(), false)
        assertEquals(reply, untouched.replyingTo)
        assertEquals(question.id, untouched.pinnedMessageId)
        assertTrue(before.afterMessageRemoval(emptySet(), emptySet(), true).inputHistory.isEmpty())
    }

    @Test
    fun discardFailureRetainsTheBannerAndLateSuccessCannotClearAnotherSession() {
        val pending = state.copy(pendingToolCallCount = 3)
        val failed = pending.afterPendingDiscard("a", false, "failed")
        assertEquals(3, failed.pendingToolCallCount)
        assertEquals("failed", failed.toast)
        assertEquals(3, pending.afterPendingDiscard("b", true, "failed").pendingToolCallCount)
        assertEquals(0, pending.afterPendingDiscard("a", true, "failed").pendingToolCallCount)
    }

    @Test
    fun damagedRowsArePreservedAndDoNotBlockTheNextValidSubmission() {
        val good = MessageOutboxEntity(
            id = "send",
            sessionId = "a",
            text = "next",
            userMessageId = question.id.toString(),
            assistantMessageId = Uuid.random().toString(),
            createdAt = 1,
            imageBase64Json = """["YWJj"]""",
        )
        val bad = listOf(
            good.copy(userMessageId = "invalid"),
            good.copy(assistantMessageId = "invalid"),
            good.copy(imageBase64Json = "broken"),
            good.copy(payloadJson = "{"),
            good.copy(sessionId = "b"),
            good.copy(queueOrder = 0),
            good.copy(id = "edit/1"),
        )
        assertNull(firstRecoverableSend("a", bad))
        val recovered = requireNotNull(firstRecoverableSend("a", bad + good + good.copy(id = "later")))
        assertEquals(good, recovered.row)
        assertEquals(listOf("YWJj"), recovered.images)
        assertEquals("broken", bad[2].imageBase64Json)
    }

    @Test
    fun retryBeforeFirstCheckpointUsesOnlyTheOriginalOutboxRecord() {
        val original = MessageOutboxEntity(
            id = "accepted",
            sessionId = "a",
            text = "original",
            userMessageId = question.id.toString(),
            assistantMessageId = Uuid.random().toString(),
            createdAt = 1,
        )
        val unrelated = original.copy(id = "other", userMessageId = Uuid.random().toString())
        val target = ChatRetryTarget("a", question.id, pendingSendId = original.id)
        assertEquals(original, firstRecoverableSend("a", listOf(unrelated, original), target)?.row)
        assertNull(firstRecoverableSend("a", listOf(unrelated), target))
        assertNull(firstRecoverableSend("a", listOf(unrelated.copy(id = original.id)), target))
    }

    @Test
    fun reasoningIsAvailableOnlyWhenItsPickerCanOpen() {
        val ordinary = MuseInputState()
        assertTrue(ordinary.canSelectReasoning())
        assertFalse(ordinary.copy(isDrawMode = true).canSelectReasoning())
        assertFalse(ordinary.copy(isStreaming = true).canSelectReasoning())
        assertFalse(ordinary.copy(isRecording = true).canSelectReasoning())
        assertFalse(ordinary.copy(allowReasoningSelection = false).canSelectReasoning())
    }

    @Test
    fun lastRowIncludesComposerClearanceEvenWhenOnlyActionsAreCovered() {
        assertEquals(80, chatTailOverflow(offset = 400, height = 380, viewportEnd = 800, afterContentPadding = 100))
        assertEquals(0, chatTailOverflow(offset = 400, height = 300, viewportEnd = 800, afterContentPadding = 100))
        assertEquals(0, chatTailOverflow(offset = 0, height = 10, viewportEnd = 800, afterContentPadding = 100))
    }
}
