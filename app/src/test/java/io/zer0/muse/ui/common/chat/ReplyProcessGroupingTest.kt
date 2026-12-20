package io.zer0.muse.ui.common.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyProcessGroupingTest {
    private fun op(
        id: String,
        kind: ReplyOperationKind = ReplyOperationKind.WEB,
        status: ReplyOperationStatus = ReplyOperationStatus.SUCCEEDED,
        durationMs: Long? = 1_000L,
    ) = ReplyOperation(id = id, kind = kind, status = status, durationMs = durationMs)

    private fun reasoning(
        id: String,
        durationMs: Long? = 1_000L,
        active: Boolean = false,
    ) = ReplyProcessEntry.Reasoning(
        ReplyReasoningSegment(id = id, text = "thought $id", durationMs = durationMs, active = active),
    )

    @Test
    fun fiveConsecutiveSuccessfulWebOperationsCollapseIntoOneGroup() {
        val entries = listOf("a", "b", "c", "d", "e").map { ReplyProcessEntry.Operation(op(it)) }
        val blocks = groupReplyProcessEntries(entries)
        assertEquals(1, blocks.size)
        val group = blocks.single() as ReplyTimelineBlock.OperationGroup
        assertEquals(ReplyOperationKind.WEB, group.kind)
        assertEquals(listOf("a", "b", "c", "d", "e"), group.operations.map { it.id })
        assertTrue(group.key.isNotBlank())
    }

    @Test
    fun failedOperationSplitsSuccessfulRunsIntoIndependentRows() {
        val entries = listOf(
            ReplyProcessEntry.Operation(op("a")),
            ReplyProcessEntry.Operation(op("b")),
            ReplyProcessEntry.Operation(op("failed", status = ReplyOperationStatus.FAILED)),
            ReplyProcessEntry.Operation(op("c")),
            ReplyProcessEntry.Operation(op("d")),
        )
        val blocks = groupReplyProcessEntries(entries)
        assertEquals(3, blocks.size)
        assertEquals(listOf("a", "b"), (blocks[0] as ReplyTimelineBlock.OperationGroup).operations.map { it.id })
        val failureRow = blocks[1] as ReplyTimelineBlock.OperationRow
        assertEquals("failed", failureRow.operation.id)
        assertEquals(ReplyOperationStatus.FAILED, failureRow.operation.status)
        assertEquals(listOf("c", "d"), (blocks[2] as ReplyTimelineBlock.OperationGroup).operations.map { it.id })
    }

    @Test
    fun reasoningInterleavedWithOperationsKeepsOriginalOrder() {
        val entries = listOf(
            reasoning("r1"),
            ReplyProcessEntry.Operation(op("a")),
            ReplyProcessEntry.Operation(op("b")),
            reasoning("r2"),
            ReplyProcessEntry.Operation(op("c", kind = ReplyOperationKind.READ)),
            ReplyProcessEntry.Operation(op("d", kind = ReplyOperationKind.READ)),
        )
        val blocks = groupReplyProcessEntries(entries)
        assertEquals(4, blocks.size)
        assertEquals("r1", (blocks[0] as ReplyTimelineBlock.ReasoningBlock).segment.id)
        assertEquals(ReplyOperationKind.WEB, (blocks[1] as ReplyTimelineBlock.OperationGroup).kind)
        assertEquals("r2", (blocks[2] as ReplyTimelineBlock.ReasoningBlock).segment.id)
        assertEquals(ReplyOperationKind.READ, (blocks[3] as ReplyTimelineBlock.OperationGroup).kind)
    }

    @Test
    fun singleOperationAndDifferentKindsStayIndependentRows() {
        val entries = listOf(
            ReplyProcessEntry.Operation(op("web", kind = ReplyOperationKind.WEB)),
            ReplyProcessEntry.Operation(op("read1", kind = ReplyOperationKind.READ)),
            ReplyProcessEntry.Operation(op("read2", kind = ReplyOperationKind.READ)),
            ReplyProcessEntry.Operation(op("search1", kind = ReplyOperationKind.SEARCH)),
        )
        val blocks = groupReplyProcessEntries(entries)
        assertEquals(3, blocks.size)
        assertTrue(blocks[0] is ReplyTimelineBlock.OperationRow)
        val group = blocks[1] as ReplyTimelineBlock.OperationGroup
        assertEquals(ReplyOperationKind.READ, group.kind)
        assertEquals(listOf("read1", "read2"), group.operations.map { it.id })
        assertTrue(blocks[2] is ReplyTimelineBlock.OperationRow)
    }

    @Test
    fun attentionAndPendingStatesNeverJoinGroups() {
        val states = listOf(
            ReplyOperationStatus.RUNNING,
            ReplyOperationStatus.WAITING,
            ReplyOperationStatus.PREPARING,
            ReplyOperationStatus.TIMED_OUT,
            ReplyOperationStatus.BLOCKED,
            ReplyOperationStatus.CANCELLED,
            ReplyOperationStatus.UNKNOWN,
            ReplyOperationStatus.SUBMITTED,
        )
        val entries = states.flatMapIndexed { index, status ->
            listOf(
                ReplyProcessEntry.Operation(op("first-$index", status = status)),
                ReplyProcessEntry.Operation(op("second-$index", status = status)),
            )
        }
        val blocks = groupReplyProcessEntries(entries)
        assertEquals(states.size * 2, blocks.size)
        assertTrue(blocks.all { it is ReplyTimelineBlock.OperationRow })
    }

    @Test
    fun writeAndCommandOperationsAreNotGrouped() {
        val entries = listOf(
            ReplyProcessEntry.Operation(op("w1", kind = ReplyOperationKind.WRITE)),
            ReplyProcessEntry.Operation(op("w2", kind = ReplyOperationKind.WRITE)),
            ReplyProcessEntry.Operation(op("c1", kind = ReplyOperationKind.COMMAND)),
            ReplyProcessEntry.Operation(op("c2", kind = ReplyOperationKind.COMMAND)),
        )
        val blocks = groupReplyProcessEntries(entries)
        assertEquals(4, blocks.size)
        assertTrue(blocks.all { it is ReplyTimelineBlock.OperationRow })
    }

    @Test
    fun unknownDurationKeepsSummaryFreeOfUnknownDurationPlaceholder() {
        val process = ReplyProcess(
            entries = listOf(ReplyProcessEntry.Operation(op("a", durationMs = null))),
            roundDurationMs = null,
            roundActive = false,
        )
        val summary = summarizeReplyProcess(process)
        assertNull(summary.durationMs)
        assertEquals(1, summary.operationCount)
    }

    @Test
    fun summaryUsesRoundDurationOrThinkingFallbackAndCountsFailures() {
        val process = ReplyProcess(
            entries = listOf(
                reasoning("r1", durationMs = 1_000L),
                reasoning("r2", durationMs = 2_000L),
                ReplyProcessEntry.Operation(op("a")),
                ReplyProcessEntry.Operation(op("b", status = ReplyOperationStatus.FAILED)),
                ReplyProcessEntry.Operation(op("c", status = ReplyOperationStatus.TIMED_OUT)),
            ),
            roundDurationMs = 6_000L,
        )
        val summary = summarizeReplyProcess(process, extraCount = 2)
        assertEquals(2, summary.thinkingCount)
        assertEquals(1 + 1 + 1 + 2, summary.operationCount)
        assertEquals(2, summary.failedCount)
        assertEquals(3_000L, summary.thinkingDurationMs)
        assertEquals(6_000L, summary.durationMs)

        val thinkingOnly = summarizeReplyProcess(
            ReplyProcess(entries = listOf(reasoning("r1", durationMs = 1_500L), reasoning("r2", durationMs = 500L))),
        )
        assertEquals(2_000L, thinkingOnly.thinkingDurationMs)
        assertEquals(2_000L, thinkingOnly.durationMs)
    }

    @Test
    fun activeRoundIgnoresStaleRecordedDuration() {
        val process = ReplyProcess(
            entries = listOf(ReplyProcessEntry.Operation(op("a", durationMs = 1_000L))),
            roundDurationMs = 9_000L,
            roundActive = true,
        )
        val summary = summarizeReplyProcess(process, roundElapsedMs = null)
        assertNull(summary.durationMs)
    }

    @Test
    fun groupDurationAndStepIndexFollowOperationOrder() {
        val operations = listOf(
            op("a", durationMs = 1_200L),
            op("b", durationMs = 800L),
            op("c", durationMs = null),
        )
        assertEquals(2_000L, operationGroupDurationMs(operations.take(2)))
        assertNull(operationGroupDurationMs(operations))
        assertEquals(1, activeOperationStepIndex(operations, operations[0]))
        assertEquals(3, activeOperationStepIndex(operations, operations[2]))
    }
}
