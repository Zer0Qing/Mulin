package io.zer0.muse.ui.chat

import io.zer0.ai.core.CallReceipt
import io.zer0.ai.core.CallReceiptStatus
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.chat.ToolRecoveryKey
import io.zer0.muse.data.session.MessageMarkers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class Ux89ReplyRecoveryActionsTest {
    private val question = UIMessage(role = MessageRole.USER, content = "Question")
    private val reply = UIMessage(role = MessageRole.ASSISTANT, content = MessageMarkers.NO_VISIBLE_REPLY)
    private val messages = listOf(question, reply)

    @Test
    fun missingTextOnlyOffersToCompleteTheBody() {
        assertEquals(ReplyContinuationAction.COMPLETE_BODY, replyContinuationAction(false, reply))
        val continued = continuationReply(reply)
        assertEquals(reply.id, continued?.id)
        assertEquals("", continued?.content)
        assertEquals(
            ReplyContinuationAction.COMPLETE_BODY,
            replyContinuationAction(false, reply.copy(content = MessageMarkers.INTERRUPTED)),
        )
    }

    @Test
    fun aLengthLimitKeepsTheExistingPrefixIncludingOldLocalizedMarkers() {
        val suffixes = listOf(MessageMarkers.truncatedSuffix, "\n\n(Reply truncated due to length limit)")
        for (suffix in suffixes) {
            val shortened = reply.copy(content = "Original body" + suffix)
            assertEquals(ReplyContinuationAction.KEEP_WRITING, replyContinuationAction(false, shortened))
            assertEquals("Original body", continuationReply(shortened)?.content)
        }
    }

    @Test
    fun aStoppedReplyWithVisibleTextOffersToRewriteTheBody() {
        val suffixes = listOf(MessageMarkers.interruptedSuffix, "\n\n[已中断]")
        for (suffix in suffixes) {
            assertEquals(
                ReplyContinuationAction.REWRITE_BODY,
                replyContinuationAction(false, reply.copy(content = "Original body" + suffix)),
            )
        }
    }

    @Test
    fun activeCompletedUserAndCallReceiptMessagesHaveNoRecoveryAction() {
        assertNull(replyContinuationAction(true, reply))
        assertNull(replyContinuationAction(false, reply.copy(content = "Complete reply")))
        assertNull(replyContinuationAction(false, reply.copy(content = "Example ${MessageMarkers.TRUNCATED} in the middle.")))
        assertNull(replyContinuationAction(false, reply.copy(role = MessageRole.USER)))
        val receipt = CallReceipt(
            callId = Uuid.random(),
            startedAt = 0,
            endedAt = 1,
            status = CallReceiptStatus.COMPLETED,
            turns = emptyList(),
        )
        assertNull(replyContinuationAction(false, reply.copy(callReceipt = receipt)))
    }

    @Test
    fun unknownResultOnlyOffersReviewEvenAlongsideSavedResultsAndPendingInstall() {
        val recovery = recovery(savedResults = 1, unknownResults = 1, pendingInstall = true)
        assertEquals(ReplyToolRecoveryAction.REVIEW_UNKNOWN, recovery.replyRecoveryAction(messages))
        assertEquals(ReplyToolRecoveryAction.REVIEW_UNKNOWN, recovery.replyRecoveryAction(emptyList()))
    }

    @Test
    fun knownRecoveryDistinguishesSavedResultsPendingInstallAndBodyOnly() {
        assertEquals(ReplyToolRecoveryAction.USE_SAVED_RESULTS, recovery(savedResults = 2).replyRecoveryAction(messages))
        assertEquals(
            ReplyToolRecoveryAction.CONFIRM_INSTALL,
            recovery(savedResults = 1, pendingInstall = true).replyRecoveryAction(messages),
        )
        assertEquals(ReplyToolRecoveryAction.COMPLETE_BODY, recovery().replyRecoveryAction(messages))
    }

    @Test
    fun savedResultsForAnotherReplyCannotBeUsedInThisReply() {
        assertEquals(
            ReplyToolRecoveryAction.REVIEW_OTHER_REPLY,
            recovery(savedResults = 2).replyRecoveryAction(listOf(question, reply.copy(id = Uuid.random()))),
        )
    }

    @Test
    fun unknownResultsBlockNewVersionsAndRetriesForTheSameQuestion() {
        val recovery = recovery(unknownResults = 1)
        assertTrue(recovery.blocksReplyAction(reply.id.toString(), null))
        assertTrue(recovery.blocksReplyAction(Uuid.random().toString(), question.id.toString()))
        assertTrue(recovery.blocksReplyAction(null, question.id.toString()))
        assertFalse(recovery.blocksReplyAction(null, Uuid.random().toString()))
    }

    @Test
    fun anUnboundUnknownResultBlocksRetriesAndKnownBatchesBlockOnlyTheirReply() {
        val unknown = recovery(unknownResults = 1).copy(assistantId = null, questionId = null)
        assertTrue(unknown.blocksReplyAction(reply.id.toString(), question.id.toString()))
        val saved = recovery(savedResults = 2)
        assertTrue(saved.blocksReplyAction(reply.id.toString(), question.id.toString()))
        assertFalse(saved.blocksReplyAction(Uuid.random().toString(), question.id.toString()))
    }

    private fun recovery(savedResults: Int = 0, unknownResults: Int = 0, pendingInstall: Boolean = false): ChatToolRecoverySummary =
        ChatToolRecoverySummary(
            key = ToolRecoveryKey(turnId = "turn", generationId = "generation", legacyBatchTime = null),
            assistantId = reply.id.toString(),
            questionId = question.id.toString(),
            recordCount = 3,
            savedResults = savedResults,
            unknownResults = unknownResults,
            pendingInstall = pendingInstall,
        )
}
