package io.zer0.muse.ui.chat

import io.zer0.muse.ui.common.chat.ReplyOperation
import io.zer0.muse.ui.common.chat.ReplyOperationKind
import io.zer0.muse.ui.common.chat.ReplyOperationStatus
import io.zer0.muse.ui.common.chat.featuredReplyOperation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProcessCardSummaryPriorityTest {
    private val running = operation("running", ReplyOperationStatus.RUNNING)
    private val waiting = operation("waiting", ReplyOperationStatus.WAITING)
    private val failed = operation("failed", ReplyOperationStatus.FAILED)
    private val done = operation("done", ReplyOperationStatus.SUCCEEDED)
    private val unknown = operation("unknown", ReplyOperationStatus.UNKNOWN)

    @Test fun approvalStaysVisibleAlongsideParallelRunningAndFailedSteps() {
        assertEquals(waiting, featuredReplyOperation(listOf(waiting, failed, running), thinking = false))
    }

    @Test fun failureRemainsVisibleWhenTheFollowingStepSucceeds() {
        assertEquals(failed, featuredReplyOperation(listOf(failed, done), thinking = false))
    }

    @Test fun historicalUnknownStaysVisibleInTheCollapsedTitle() {
        assertEquals(unknown, featuredReplyOperation(listOf(unknown, done), thinking = false))
    }

    @Test fun runningOperationTakesPrecedenceOverAnEarlierSuccess() {
        assertEquals(running, featuredReplyOperation(listOf(done, running), thinking = false))
    }

    @Test fun thinkingTakesPrecedenceOverACompletedOperationOnly() {
        assertNull(featuredReplyOperation(listOf(done), thinking = true))
        assertEquals(failed, featuredReplyOperation(listOf(failed), thinking = true))
    }

    private fun operation(id: String, status: ReplyOperationStatus) = ReplyOperation(id, ReplyOperationKind.COMMAND, status)
}
