package io.zer0.muse.ui.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ToolCallInfo
import io.zer0.ai.core.ToolProcessEvidence
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.muse.tools.APPROVAL_WAIT_LABEL
import io.zer0.muse.ui.common.chat.ReplyOperationKind
import io.zer0.muse.ui.common.chat.ReplyTimelineBlock
import io.zer0.muse.ui.common.chat.groupReplyProcessEntries
import io.zer0.muse.ui.common.chat.summarizeReplyProcess
import io.zer0.muse.ui.common.chat.ReplyOperationStatus
import io.zer0.muse.ui.common.chat.ReplyProcessEntry
import io.zer0.muse.ui.taskcard.TaskStep
import io.zer0.muse.ui.taskcard.TaskStepStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatReplyTraceTest {
    private val reply = UIMessage(role = MessageRole.ASSISTANT, content = "The file is ready.")
    private val parentId = reply.id.toString()

    @Test
    fun repeatedReceiptsDeduplicateButDifferentCallsToTheSameToolCount() {
        val first = receipt("one", start = 1_000, finish = 6_000)
        val repeat = receipt("one", start = 1_000, finish = 6_000)
        val second = receipt("two", start = 2_000, finish = 8_000)
        val other = receipt("one", generation = "next", start = 8_000, finish = 9_000)

        val stale = receipt("one", status = "APPROVAL_PENDING")
        val trace = project(reply, listOf(first, repeat, stale, second)).process
        assertEquals(2, trace.operations.count { it.countable })
        assertEquals(listOf(5_000L, 6_000L), trace.operations.map { it.durationMs })
        assertEquals(7_000L, trace.toolSpanMs)
        assertNull(trace.roundDurationMs)
        assertEquals(3, project(reply, listOf(first, repeat, second, other)).process.operations.size)
        assertNull(project(reply, listOf(first, second, other)).process.toolSpanMs)
    }

    @Test
    fun operationVisibilityUsesParentOwnershipAndPreservesNativeContent() {
        val tool = receipt("own")
        val outsider = receipt("foreign").copy(parentMessageId = "another-reply")
        val deliverable = receipt("card", name = "show_card")
        val plan = receipt("plan", name = "update_plan_step")
        assertEquals(listOf(tool, deliverable, plan), toolReceiptParents(listOf(outsider, tool, reply, deliverable, plan))[parentId])
        assertTrue(isReplyTraceOnlyReceipt(tool))
        assertFalse(isReplyTraceOnlyReceipt(deliverable))
        assertFalse(isReplyTraceOnlyReceipt(plan))
        assertFalse(isReplyTraceOnlyReceipt(tool.copy(imageUrls = listOf("sample.png"))))
        assertEquals(2, project(reply, listOf(tool, deliverable, plan)).process.operations.size)
    }

    @Test
    fun fiveVisibleReplyVersionsCountOnlyTheirOwnLegacyToolReceipts() {
        val replies = List(5) { UIMessage(role = MessageRole.ASSISTANT, content = "Fixture reply $it") }
        val legacyCards = listOf(0, 0, 2).map { index ->
            UIMessage(
                role = MessageRole.ASSISTANT,
                content = "",
                parentMessageId = replies[index].id.toString(),
                toolCallInfo = ToolCallInfo("branch_fixture", "{}", "done", true, durationMs = 200),
            )
        }
        val displayedCounts = replies.map { owner ->
            val owned = toolReceiptParents(listOf(owner) + legacyCards)[owner.id.toString()].orEmpty()
            project(owner, owned).process.operations.count { it.countable }
        }
        assertEquals(listOf(2, 0, 1, 0, 0), displayedCounts)
    }

    @Test
    fun pendingApprovalAndUndispatchedStepsHaveNoMadeUpDurationOrCount() {
        val waiting = step("one", TaskStepStatus.RUNNING).copy(progressText = APPROVAL_WAIT_LABEL, startedAt = 1_000)
        val queued = step("two", TaskStepStatus.PENDING)
        val preparing = step("three", TaskStepStatus.RUNNING).copy(startedAt = 2_000)
        val live = project(reply, emptyList(), listOf(waiting, queued, preparing), active = true).process

        assertEquals(listOf(ReplyOperationStatus.WAITING, ReplyOperationStatus.PREPARING), live.operations.map { it.status })
        assertEquals(0, live.operations.count { it.countable })
        assertNull(live.toolSpanMs)
        val onlyQueued = project(reply, emptyList(), listOf(queued), active = true).process.operations.single()
        assertEquals(ReplyOperationStatus.PREPARING, onlyQueued.status)
        assertFalse(onlyQueued.countable)
    }

    @Test
    fun explicitRetryUpdatesTheLogicalStepAndPreservesTheOriginalStepCount() {
        val failed = receipt("one", status = "FAILED", start = 1_000, finish = 1_200)
        val retry = step("retry-token", TaskStepStatus.SUCCESS).copy(
            traceCallId = "one",
            traceAttempts = 2,
            traceDispatchedAt = 4_000,
            traceFinishedAt = 4_500,
        )
        val operations = project(reply, listOf(failed), listOf(retry)).process.operations
        assertEquals(1, operations.size)
        assertEquals(ReplyOperationStatus.SUCCEEDED, operations.single().status)
        assertEquals(2, operations.single().attempts)
        assertEquals(500L, operations.single().durationMs)
    }

    @Test
    fun hidesReasoningButKeepsOperationsAndNeverUsesPayloadAsAProcessSummary() {
        val finished = receipt("one", reasoning = "A public summary")
        val visible = project(reply.copy(reasoning = "Check the final file"), listOf(finished)).process.entries
        val hidden = project(reply.copy(reasoning = "Check the final file"), listOf(finished), showReasoning = false).process.entries
        assertEquals(2, visible.filterIsInstance<ReplyProcessEntry.Reasoning>().size)
        assertEquals(1, hidden.filterIsInstance<ReplyProcessEntry.Operation>().size)
        val reasoningOnly = projectChatReplyTrace(
            reply,
            ChatReplyTrace(listOf(finished), false, false, null, showOperations = false),
            emptyList(),
            showReasoning = true,
            currentReasoningMs = null,
            thinkingActive = false,
        ).process.entries
        assertEquals(1, reasoningOnly.size)
        assertTrue(reasoningOnly.single() is ReplyProcessEntry.Reasoning)
        assertFalse(visible.toString().contains("generated-private-output"))
        assertFalse(visible.toString().contains("generated-private-argument"))
    }

    @Test
    fun backgroundSubmissionDoesNotClaimExecutionCompletionAndPollingDoesNotCount() {
        val submitted = receipt("queued", name = "terminal_job_start", start = 1_000, finish = 1_020)
        val lookup = receipt("lookup", name = "terminal_job_status", start = 2_000, finish = 2_010)
        val operation = project(reply, listOf(submitted, lookup)).process.operations.single()
        assertEquals(ReplyOperationStatus.SUBMITTED, operation.status)
        assertTrue(operation.countable)
    }

    @Test
    fun historicalUnknownAndTurnDurationUseIndependentEvidence() {
        val stale = receipt("one", status = "APPROVAL_PENDING")
        val legacy = receipt("old").copy(toolCallInfo = ToolCallInfo("terminal_exec", "{}", "", false))
        val trace = project(reply.copy(durationMs = 9_000), listOf(stale, legacy)).process
        assertTrue(trace.operations.all { it.status == ReplyOperationStatus.UNKNOWN && !it.countable })
        assertNull(trace.roundDurationMs)
        val modelReceipt = """{"selection":{},"request":{}}"""
        val elapsed = recordChatReplyElapsed(modelReceipt, 12_000)
        assertEquals(12_000L, recordedChatReplyElapsed(elapsed))
        assertEquals(modelReceipt, chatReasoningReceipt(elapsed))
        assertNull(recordedChatReplyElapsed(recordChatReplyElapsed(elapsed, null)))
    }

    @Test
    fun wipedOwnerBetweenRoundsStaysRenderableAndKeepsAllReceiptsFolded() {
        val wipedOwner = UIMessage(role = MessageRole.ASSISTANT, content = "", reasoning = null)
        val ownerId = wipedOwner.id.toString()
        val first = receipt("call-1", name = "web_search", start = 1_000, finish = 1_500, reasoning = "Round 1 thinking")
            .copy(parentMessageId = ownerId)
        val second = receipt("call-2", name = "browser_navigate", start = 2_000, finish = 2_400, reasoning = "Round 2 thinking")
            .copy(parentMessageId = ownerId)
        val all = listOf(first, second, wipedOwner)

        val index = buildChatReplyTraceIndex(all, includeOperations = true, includeReasoning = true)
        assertTrue(ownerId in index.ownerIds)
        assertEquals(ownerId, index.ownerByHiddenReceipt[first.id.toString()])
        assertEquals(ownerId, index.ownerByHiddenReceipt[second.id.toString()])

        fun renderable(message: UIMessage) = isRenderableChatWindowMessage(
            message = message,
            showToolCallDetails = true,
            showProcess = true,
            planMessageIds = emptySet(),
            traceIndex = index,
            taskCardOwnerIds = emptySet(),
            hasMultipleBranches = false,
            baseRenderable = { it.content.isNotBlank() || !it.reasoning.isNullOrBlank() || it.toolCallInfo != null },
        )
        assertTrue("wiped owner must stay renderable", renderable(wipedOwner))
        assertFalse("folded receipt must not render standalone", renderable(first))
        assertFalse("folded receipt must not render standalone", renderable(second))

        val projected = projectChatReplyTrace(
            owner = wipedOwner,
            trace = ChatReplyTrace(index.receiptsByOwner[ownerId].orEmpty(), active = true, toolRoundActive = false, elapsedOriginMs = 1_000, generationId = "gen"),
            taskSteps = emptyList(),
            showReasoning = true,
            currentReasoningMs = null,
            thinkingActive = false,
        ).process
        assertEquals(2, projected.operations.size)
        assertEquals(2, projected.entries.filterIsInstance<ReplyProcessEntry.Reasoning>().size)
    }

    @Test
    fun activeTaskCardOwnerStaysRenderableAndPinnedOrDeliverableReceiptsStayVisible() {
        val activeOwner = UIMessage(role = MessageRole.ASSISTANT, content = "", reasoning = null)
        val ownerId = activeOwner.id.toString()
        val deliverable = receipt("card", name = "show_card").copy(parentMessageId = ownerId)
        val pinned = receipt("pinned", name = "terminal_exec").copy(parentMessageId = ownerId)
        val withImage = receipt("img", name = "terminal_exec").copy(parentMessageId = ownerId, imageUrls = listOf("a.png"))
        val hidden = receipt("hide", name = "terminal_exec").copy(parentMessageId = ownerId)
        val index = buildChatReplyTraceIndex(
            listOf(deliverable, pinned, withImage, hidden, activeOwner),
            includeOperations = true,
            includeReasoning = true,
            pinnedReceiptIds = setOf(pinned.id.toString()),
        )

        fun renderable(message: UIMessage, taskCardOwners: Set<String> = emptySet()) = isRenderableChatWindowMessage(
            message = message,
            showToolCallDetails = true,
            showProcess = true,
            planMessageIds = setOf(pinned.id.toString()),
            traceIndex = index,
            taskCardOwnerIds = taskCardOwners,
            hasMultipleBranches = false,
            baseRenderable = { it.content.isNotBlank() || it.toolCallInfo != null },
        )

        val emptyIndexOwner = UIMessage(role = MessageRole.ASSISTANT, content = "", reasoning = null)
        assertTrue(
            isRenderableChatWindowMessage(
                message = emptyIndexOwner,
                showToolCallDetails = true,
                showProcess = true,
                planMessageIds = emptySet(),
                traceIndex = ChatReplyTraceIndex(emptyMap(), emptyMap()),
                taskCardOwnerIds = setOf(emptyIndexOwner.id.toString()),
                hasMultipleBranches = false,
                baseRenderable = { false },
            ),
        )
        assertFalse(renderable(hidden))
        assertTrue(renderable(deliverable))
        assertTrue(renderable(pinned))
        assertTrue(renderable(withImage))
    }

    @Test
    fun matchingDraftReceiptDeduplicatesWhileRoundIsActiveEvenBeforeToolingPhase() {
        val owner = reply.copy(reasoning = "Shared round thinking")
        val draft = receipt("call-draft", reasoning = "Shared round thinking")
        val entries = projectChatReplyTrace(
            owner = owner,
            trace = ChatReplyTrace(listOf(draft), active = true, toolRoundActive = false, elapsedOriginMs = 1_000, generationId = "gen"),
            taskSteps = emptyList(),
            showReasoning = true,
            currentReasoningMs = null,
            thinkingActive = false,
        ).process.entries
        assertEquals(1, entries.filterIsInstance<ReplyProcessEntry.Reasoning>().size)
    }

    @Test
    fun toolLookupsFollowTheirParentAcrossInterjectionReentryAndLateReceipts() {
        val owner = reply.copy(content = "")
        val next = UIMessage(role = MessageRole.ASSISTANT, content = "Next")
        val steering = UIMessage(role = MessageRole.USER, content = "Another point", parentMessageId = parentId)
        val first = receipt("a", name = "find_tools", start = 1_000, finish = 1_200)
        val late = receipt("b", name = "find_tools", start = 1_300, finish = 1_600)
            .copy(parentMessageId = null, parentGroupId = parentId)
        val other = first.copy(id = kotlin.uuid.Uuid.random(), parentMessageId = next.id.toString())
        val orphan = late.copy(id = kotlin.uuid.Uuid.random(), parentMessageId = "absent")
        val messages = listOf(first, owner, steering, next, other, late, orphan)
        val restored = AppJson.decodeFromString<List<UIMessage>>(AppJson.encodeToString(messages))
        for (snapshot in listOf(messages, restored)) {
            val index = buildChatReplyTraceIndex(snapshot, includeOperations = true, includeReasoning = true)
            assertEquals(listOf(first, late), index.receiptsByOwner[parentId])
            assertEquals(listOf(other), index.receiptsByOwner[next.id.toString()])
            assertEquals(parentId, index.ownerByHiddenReceipt[late.id.toString()])
            assertFalse(orphan.id.toString() in index.ownerByHiddenReceipt)
            val trace = project(owner, index.receiptsByOwner.getValue(parentId))
            assertEquals(2, trace.detailsById.size)
            val group = groupReplyProcessEntries(trace.process.entries).single() as ReplyTimelineBlock.OperationGroup
            assertEquals(ReplyOperationKind.SEARCH, group.kind)
            assertEquals(2, group.operations.size)
            assertEquals(0, summarizeReplyProcess(trace.process).failedCount)
            assertEquals(600L, trace.process.toolSpanMs)
        }
    }

    @Test
    fun liveLookupResolvesOnceAcrossTaskLateCompletionAndContinuation() {
        val pending = receipt("a", name = "find_tools", status = "APPROVAL_PENDING")
        val done = receipt("a", name = "find_tools", start = 50, finish = 80).copy(id = pending.id)
        val running = step("a", TaskStepStatus.RUNNING).copy(toolName = "find_tools", traceDispatchedAt = 50)
        val initial = project(reply, emptyList(), listOf(running), active = true).process.operations.single()
        assertEquals(ReplyOperationStatus.RUNNING, initial.status)
        val live = project(reply, listOf(pending, done, pending), listOf(running), active = true)
        assertEquals(ReplyOperationStatus.SUCCEEDED, live.process.operations.single().status)
        assertEquals(done, live.detailsById.values.single())
        assertEquals(1, summarizeReplyProcess(live.process).operationCount)
        val resumed = receipt("a", name = "find_tools", generation = "continued")
        val mixed = project(reply, listOf(done, receipt("read", name = "read_file", start = 80, finish = 90), resumed))
        assertEquals(3, summarizeReplyProcess(mixed.process).operationCount)
        assertEquals(3, groupReplyProcessEntries(mixed.process.entries).size)
        assertNull(mixed.process.toolSpanMs)
    }

    @Test
    fun lookupApprovalsFailuresDeliverablesAndPinnedRowsKeepTheirOwnSurface() {
        val success = receipt("one", name = "find_tools")
        val failure = receipt("failed", name = "find_tools", status = "FAILED", start = 20, finish = 30)
        val approval = receipt("pending", name = "find_tools", status = "APPROVAL_PENDING")
        val artifact = success.copy(id = kotlin.uuid.Uuid.random(), artifactIds = listOf("preview"))
        val index = buildChatReplyTraceIndex(
            listOf(reply, success, failure, approval, artifact), true, true,
            pinnedReceiptIds = setOf(success.id.toString()),
        )
        assertTrue(index.ownerByHiddenReceipt.isEmpty())
        assertFalse(success in index.receiptsByOwner.getValue(parentId))
        assertEquals(1, summarizeReplyProcess(project(reply, listOf(failure)).process).failedCount)
        assertTrue(buildChatReplyTraceIndex(listOf(reply, success), true, true, selectionMode = true).ownerIds.isEmpty())
        assertTrue(buildChatReplyTraceIndex(listOf(reply, success), false, true).ownerIds.isEmpty())
    }

    @Test
    fun undispatchedCancellationAndHiddenStepsDoNotCreateEmptyRows() {
        val owner = reply.copy(content = "")
        val placeholder = receipt("stop", name = "find_tools", status = "INTERRUPTED")
        val cancelled = placeholder.copy(toolCallInfo = requireNotNull(placeholder.toolCallInfo).copy(result = ""))
        val silent = receipt("poll", name = "terminal_poll", reasoning = "Hidden thought")
        val index = buildChatReplyTraceIndex(listOf(owner, silent, cancelled), true, false)
        assertTrue(index.ownerIds.isEmpty())
        assertFalse(
            isRenderableChatWindowMessage(cancelled, true, true, emptySet(), index, emptySet(), false) { true },
        )
        val task = step("stop", TaskStepStatus.CANCELLED).copy(toolName = "find_tools")
        assertTrue(project(owner, listOf(cancelled), listOf(task)).process.entries.isEmpty())
        val dispatched = task.copy(traceDispatchedAt = 50)
        val real = project(owner, emptyList(), listOf(dispatched)).process
        assertEquals(ReplyOperationStatus.CANCELLED, real.operations.single().status)
        assertEquals(0, summarizeReplyProcess(real).failedCount)
    }

    private fun project(
        owner: UIMessage,
        receipts: List<UIMessage>,
        steps: List<TaskStep> = emptyList(),
        showReasoning: Boolean = true,
        active: Boolean = false,
    ) = projectChatReplyTrace(
        owner,
        ChatReplyTrace(receipts, active, active, null, "gen"),
        steps,
        showReasoning,
        currentReasoningMs = null,
        thinkingActive = false,
    )

    private fun step(call: String, status: TaskStepStatus) = TaskStep(
        id = "step-$call",
        title = "Operation",
        status = status,
        toolName = "terminal_exec",
        toolCallId = call,
        traceGenerationId = "gen",
    )

    private fun receipt(
        id: String,
        generation: String = "gen",
        name: String = "terminal_exec",
        status: String = "SUCCESS",
        start: Long? = null,
        finish: Long? = null,
        reasoning: String? = null,
    ) = UIMessage(
        role = MessageRole.ASSISTANT,
        content = "",
        parentMessageId = parentId,
        toolCallInfo = ToolCallInfo(
            toolName = name,
            arguments = "generated-private-argument",
            result = "generated-private-output",
            isSuccess = status == "SUCCESS",
            processEvidence = ToolProcessEvidence(id, generation, status, start, finish, reasoning),
        ),
    )
}
