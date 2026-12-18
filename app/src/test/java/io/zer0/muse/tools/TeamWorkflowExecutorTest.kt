package io.zer0.muse.tools

import io.mockk.coEvery
import io.mockk.mockk
import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatCompletion
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.ConcurrentLinkedQueue

class TeamWorkflowExecutorTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun conditionalDecisionFailureDoesNotExecuteTheSideEffectingNode() = runBlocking {
        val calls = mutableListOf<String>()
        val chatService = mockk<ChatService>()
        coEvery {
            // 用 any() 匹配可选参数：实际调用还带 reasoningLevel 等，
            // 写死具体参数会让 mock 在实现调整后静默失配（表现为「条件判断恒失败」）。
            chatService.completeText(
                messages = any(),
                temperature = any(),
                maxTokens = any(),
                reasoningLevel = any(),
                utilityPurpose = io.zer0.ai.core.UtilityPurpose.AGENT_BACKGROUND,
            )
        } throws IllegalStateException("provider unavailable")

        val executor = TeamWorkflowExecutor(
            delegate = { request ->
                calls += request.requestId
                DelegationContract.DelegationResult(
                    requestId = request.requestId,
                    success = true,
                    resultText = "completed",
                )
            },
            chatService = chatService,
            concurrencyLimiter = AgentConcurrencyLimiter(),
        )

        val result = executor.execute(
            workflow = DelegationContract.TeamWorkflow(
                nodes = listOf(
                    node("prepare", "assistant-a"),
                    node(
                        id = "send",
                        assistantId = "assistant-b",
                        dependsOn = listOf("prepare"),
                        mode = DelegationContract.TeamWorkflowNode.Mode.CONDITIONAL,
                    ),
                ),
            ),
            teamTask = "run guarded action",
            parentRequestId = "team-1",
            teamMembers = emptyList(),
        )

        assertFalse(result.success)
        assertEquals(listOf("team-1/prepare"), calls)
        assertTrue(result.error.orEmpty().contains("条件"))
    }

    @Test
    fun conditionalNoSkipsDependentNodesInsteadOfExecutingThem() = runBlocking {
        val calls = mutableListOf<String>()
        val chatService = mockk<ChatService>()
        coEvery {
            // 用 any() 匹配可选参数：实际调用还带 reasoningLevel 等，
            // 写死具体参数会让 mock 在实现调整后静默失配（表现为「条件判断恒失败」）。
            chatService.completeText(
                messages = any(),
                temperature = any(),
                maxTokens = any(),
                reasoningLevel = any(),
                utilityPurpose = io.zer0.ai.core.UtilityPurpose.AGENT_BACKGROUND,
            )
        } returns ChatCompletion(text = "NO")

        val executor = TeamWorkflowExecutor(
            delegate = { request ->
                calls += request.requestId
                DelegationContract.DelegationResult(
                    requestId = request.requestId,
                    success = true,
                    resultText = "completed",
                )
            },
            chatService = chatService,
            concurrencyLimiter = AgentConcurrencyLimiter(),
        )

        val result = executor.execute(
            workflow = DelegationContract.TeamWorkflow(
                nodes = listOf(
                    node("prepare", "assistant-a"),
                    node(
                        id = "guard",
                        assistantId = "assistant-b",
                        dependsOn = listOf("prepare"),
                        mode = DelegationContract.TeamWorkflowNode.Mode.CONDITIONAL,
                    ),
                    node(
                        id = "send",
                        assistantId = "assistant-c",
                        dependsOn = listOf("guard"),
                    ),
                ),
            ),
            teamTask = "run guarded action",
            parentRequestId = "team-2",
            teamMembers = emptyList(),
        )

        assertTrue(result.success)
        assertEquals(listOf("team-2/prepare"), calls)
        assertEquals(3, result.subResults.size)
        assertTrue(result.subResultTree.orEmpty().any { it.requestId == "team-2/guard" && it.status == "skipped" })
        assertTrue(result.subResultTree.orEmpty().any { it.requestId == "team-2/send" && it.status == "skipped" })
    }

    @Test
    fun resumeKeepsRecordedConditionalSkipAndBlocksAllDependentActions() = runBlocking {
        val journal = WorkflowJournal(temporaryFolder.newFolder())
        val runId = "guarded-resume"
        val workflow = DelegationContract.TeamWorkflow(
            nodes = listOf(
                node("prepare", "assistant-a"),
                node("guard", "assistant-b", listOf("prepare"), DelegationContract.TeamWorkflowNode.Mode.CONDITIONAL),
                node("report", "assistant-c", listOf("prepare"), DelegationContract.TeamWorkflowNode.Mode.PARALLEL),
                node("inspect", "assistant-d", listOf("prepare"), DelegationContract.TeamWorkflowNode.Mode.PARALLEL),
                node("send", "assistant-e", listOf("guard"), DelegationContract.TeamWorkflowNode.Mode.PARALLEL),
                node("upload", "assistant-f", listOf("guard"), DelegationContract.TeamWorkflowNode.Mode.PARALLEL),
                node("publish", "assistant-g", listOf("send", "upload")),
            ),
        )
        val initialCalls = ConcurrentLinkedQueue<String>()
        val initial = journalExecutor(journal, initialCalls, decision = "NO").execute(
            workflow,
            "run guarded action",
            "team-resume",
            emptyList(),
            runId = runId,
        )
        val initialEntries = journal.load(runId)
        val recordedGuard = initialEntries.getValue(1)
        assertEquals(WorkflowJournal.NODE_KIND_LLM_DETERMINISTIC, recordedGuard.nodeKind)
        assertEquals("done", recordedGuard.status)
        assertEquals("(skipped)", recordedGuard.result)
        assertEquals(setOf("prepare", "report", "inspect"), initialCalls.toSet())
        assertEquals(3, initialCalls.size)

        val restartedJournal = WorkflowJournal(temporaryFolder.newFolder())
        restartedJournal.pathOf(runId).writeText(
            journal.pathOf(runId).useLines { lines ->
                // Preserve the exact records that would remain if execution stopped after the guard.
                lines.filter { line ->
                    line.isNotBlank() && io.zer0.common.AppJson.decodeFromString(
                        WorkflowJournal.Entry.serializer(), line,
                    ).nodeSeq <= 1
                }.joinToString(separator = "\n", postfix = "\n")
            },
        )
        val resumedCalls = ConcurrentLinkedQueue<String>()
        val resumed = journalExecutor(restartedJournal, resumedCalls, decision = "YES").execute(
            workflow,
            "run guarded action",
            "team-resume",
            emptyList(),
            runId = runId,
            resume = true,
        )

        assertTrue(resumed.success)
        assertEquals(setOf("report", "inspect"), resumedCalls.toSet())
        assertEquals(2, resumedCalls.size)
        assertEquals(initial.statuses(), resumed.statuses())
        for (id in listOf("guard", "send", "upload", "publish")) {
            assertEquals("skipped", resumed.statuses()["team-resume/$id"])
            assertEquals("", resumed.subResults.single { it.requestId == "team-resume/$id" }.resultText)
        }
        assertEquals(initial.resultText, resumed.resultText)
    }

    @Test
    fun resumeKeepsAnOrdinaryReplyEqualToTheSkipMarker() = runBlocking {
        val journal = WorkflowJournal(temporaryFolder.newFolder())
        val runId = "ordinary-marker"
        val workflow = DelegationContract.TeamWorkflow(
            nodes = listOf(node("prepare", "assistant-a"), node("send", "assistant-b", listOf("prepare"))),
        )
        val initial = journalExecutor(journal, ConcurrentLinkedQueue(), reply = "(skipped)")
        initial.execute(workflow, "task", "team-marker", emptyList(), runId = runId)
        val path = journal.pathOf(runId)
        val prepareRecords = path.useLines { lines ->
            lines.filter { line ->
                line.isNotBlank() && io.zer0.common.AppJson.decodeFromString(
                    WorkflowJournal.Entry.serializer(), line,
                ).nodeSeq == 0
            }.toList()
        }
        path.writeText(prepareRecords.joinToString(separator = "\n", postfix = "\n"))

        val calls = ConcurrentLinkedQueue<String>()
        val resumed = journalExecutor(journal, calls).execute(
            workflow,
            "task",
            "team-marker",
            emptyList(),
            runId = runId,
            resume = true,
        )

        assertEquals(listOf("send"), calls.toList())
        assertEquals("success", resumed.statuses()["team-marker/prepare"])
        assertEquals("(skipped)", resumed.subResults.first().resultText)
    }

    @Test
    fun resumeRequiresAnExactCheckpointForTheCurrentGuard() = runBlocking {
        val journal = WorkflowJournal(temporaryFolder.newFolder())
        val workflow = DelegationContract.TeamWorkflow(
            nodes = listOf(
                node("prepare", "assistant-a"),
                node("guard", "assistant-b", listOf("prepare"), DelegationContract.TeamWorkflowNode.Mode.CONDITIONAL),
                node("send", "assistant-c", listOf("guard")),
            ),
        )
        val runId = "checkpoint-validation"
        journalExecutor(journal, ConcurrentLinkedQueue(), decision = "NO").execute(
            workflow,
            "task",
            "team-validation",
            emptyList(),
            runId = runId,
        )
        val entries = journal.load(runId)
        val prepare = entries.getValue(0)
        val guard = entries.getValue(1)
        val mismatches = mapOf(
            "position" to guard.copy(nodeSeq = 2),
            "input key" to guard.copy(key = "different-input"),
            "state" to guard.copy(status = "failed"),
            "type" to guard.copy(nodeKind = WorkflowJournal.NODE_KIND_TOOL_ONLY),
            "content" to guard.copy(result = "(skipped) "),
            "predecessor output" to guard,
            "run identity" to guard,
            "node identity" to guard,
        )
        for ((mismatch, changed) in mismatches) {
            val restarted = WorkflowJournal(temporaryFolder.newFolder())
            val savedRunId = if (mismatch == "run identity") "other-run" else runId
            val prepareResult = if (mismatch == "predecessor output") "changed" else prepare.result
            restarted.recordRequired(runId, prepare.nodeSeq, prepare.key, prepareResult, prepare.status, prepare.nodeKind)
            restarted.recordRequired(savedRunId, changed.nodeSeq, changed.key, changed.result, changed.status, changed.nodeKind)
            val currentWorkflow = if (mismatch == "node identity") {
                workflow.copy(nodes = workflow.nodes.map { if (it.id == "guard") it.copy(assistantId = "new-assistant") else it })
            } else {
                workflow
            }
            val calls = ConcurrentLinkedQueue<String>()
            val resumed = journalExecutor(restarted, calls, decision = "YES").execute(
                currentWorkflow,
                "task",
                "team-validation",
                emptyList(),
                runId = runId,
                resume = true,
            )

            assertEquals(mismatch, listOf("guard", "send"), calls.toList())
            assertEquals(mismatch, "success", resumed.statuses()["team-validation/guard"])
        }
    }

    private fun DelegationContract.DelegationResult.statuses(): Map<String, String> =
        checkNotNull(subResultTree).associate { it.requestId to it.status }

    private fun journalExecutor(
        journal: WorkflowJournal,
        calls: ConcurrentLinkedQueue<String>,
        decision: String = "YES",
        reply: String? = null,
    ): TeamWorkflowExecutor {
        val chatService = mockk<ChatService>()
        coEvery {
            chatService.completeText(
                messages = any(),
                temperature = any(),
                maxTokens = any(),
                reasoningLevel = any(),
                utilityPurpose = io.zer0.ai.core.UtilityPurpose.AGENT_BACKGROUND,
            )
        } returns ChatCompletion(text = decision)
        return TeamWorkflowExecutor(
            delegate = { request ->
                val nodeId = request.requestId.substringAfterLast('/')
                calls.add(nodeId)
                DelegationContract.DelegationResult(
                    request.requestId,
                    true,
                    resultText = reply ?: nodeId,
                    metadata = DelegationContract.DelegationResult.ResultMetadata(assistantName = nodeId),
                )
            },
            chatService = chatService,
            concurrencyLimiter = AgentConcurrencyLimiter(),
            journal = journal,
        )
    }

    private fun node(
        id: String,
        assistantId: String,
        dependsOn: List<String> = emptyList(),
        mode: DelegationContract.TeamWorkflowNode.Mode = DelegationContract.TeamWorkflowNode.Mode.SEQUENTIAL,
    ): DelegationContract.TeamWorkflowNode = DelegationContract.TeamWorkflowNode(
        id = id,
        assistantId = assistantId,
        name = id,
        taskTemplate = id,
        dependsOn = dependsOn,
        mode = mode,
    )
}
