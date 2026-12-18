package io.zer0.muse.tools

import io.zer0.common.AppJson
import io.zer0.muse.data.SecureKeyCipher
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TeamMemberTakeoverTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun takeoverPlanReassignsOnlyRejectedUnexecutedNodeAndKeepsReusedNodes() = runBlocking {
        val a = node("a", "assistant-a")
        val c = node("c", "assistant-c")
        val b = node("b", "assistant-b", "a")
        val d = node("d", "assistant-d", "b")
        val nodes = listOf(a, c, b, d)
        val source = outcome(
            result(a, success = true, text = "A result"),
            result(c, success = true, text = "C result"),
            result(b, evidence = TeamReplayEvidence.REQUEST_REJECTED, code = 400),
            result(d, evidence = TeamReplayEvidence.DEPENDENCY_BLOCKED),
        )
        val selection = TeamRetrySelection("source", "b", takeoverToAssistantId = "assistant-new")
        val plan = checkNotNull(planTeamRetry(nodes, source, selection))
        assertEquals(setOf("a", "c"), plan.reusedMembers.keys)
        assertEquals(TeamMemberTakeover("b", "assistant-b", "assistant-new"), plan.takeovers["b"])
        assertNull(selectTeamRetry(nodes, source, selection))

        val calls = mutableListOf<Pair<String, String>>()
        val result = TeamWorkflowExecutor(
            delegate = { request ->
                calls += request.targetId to request.task
                DelegationContract.DelegationResult(request.requestId, true, resultText = "new ${request.targetId}")
            },
            concurrencyLimiter = AgentConcurrencyLimiter(),
        ).execute(
            DelegationContract.TeamWorkflow(nodes),
            "Goal",
            "attempt",
            emptyList(),
            reusedMembers = plan.reusedMembers,
            takeovers = plan.takeovers,
        )
        assertTrue(result.success)
        assertEquals(listOf("assistant-new", "assistant-d"), calls.map { it.first })
        assertTrue(calls.first().second.contains("A result"))
        assertTrue(calls.last().second.contains("new assistant-new"))
        assertEquals("A result", result.subResults.first { it.requestId == "attempt/a" }.resultText)
    }

    @Test
    fun takeoverRefusesWaitingApprovalCompletedAndUnauthorizedTargets() {
        val a = node("a", "assistant-a")
        val b = node("b", "assistant-b", "a")
        val nodes = listOf(a, b)
        val ok = result(a, success = true, text = "A")
        val rejected = result(b, evidence = TeamReplayEvidence.REQUEST_REJECTED, code = 400)
        val source = outcome(ok, rejected)
        val takeover = TeamRetrySelection("source", "b", takeoverToAssistantId = "assistant-new")

        assertNotNull(planTeamRetry(nodes, source, takeover))
        assertNull(planTeamRetry(nodes, source, takeover, awaitingUser = setOf("b")))
        assertNull(planTeamRetry(nodes, source, takeover, authorizedTarget = { false }))
        assertNull(planTeamRetry(nodes, source, takeover.copy(takeoverToAssistantId = "assistant-b")))
        assertNull(planTeamRetry(nodes, source, takeover.copy(takeoverToAssistantId = " ")))
        assertNull(
            planTeamRetry(
                nodes,
                outcome(
                    ok,
                    result(
                        b,
                        evidence = TeamReplayEvidence.REQUEST_REJECTED,
                        code = 400,
                        terminal = io.zer0.ai.core.DelegationCallState.AWAITING_APPROVAL,
                    ),
                ),
                takeover,
            ),
        )
        assertNull(planTeamRetry(nodes, outcome(ok, result(b, evidence = TeamReplayEvidence.UNKNOWN)), takeover))
        assertNull(planTeamRetry(nodes, outcome(ok, result(b, success = true, text = "done")), takeover))
    }

    @Test
    fun executorRefusesTakeoverOfReusedCompletedNode() = runBlocking {
        val b = node("b", "assistant-b")
        val calls = mutableListOf<String>()
        val result = TeamWorkflowExecutor(
            delegate = { request ->
                calls += request.targetId
                DelegationContract.DelegationResult(request.requestId, true, resultText = "x")
            },
            concurrencyLimiter = AgentConcurrencyLimiter(),
        ).execute(
            DelegationContract.TeamWorkflow(listOf(b)),
            "Goal",
            "attempt",
            emptyList(),
            reusedMembers = mapOf(
                "b" to TeamReusedMember(
                    DelegationContract.DelegationResult("attempt/b", true, resultText = "already written"),
                    "success",
                ),
            ),
            takeovers = mapOf("b" to TeamMemberTakeover("b", "assistant-b", "assistant-new")),
        )
        assertFalse(result.success)
        assertTrue(calls.isEmpty())
        assertTrue(result.error.orEmpty().contains("已完成"))
    }

    @Test
    fun executorRefusesTakeoverWhenJournalHasCompletedDelegation() = runBlocking {
        val journal = WorkflowJournal(folder.newFolder())
        val b = node("b", "assistant-b")
        val runId = "takeover-completed"
        journal.recordRequired(runId, 0, "some-key", "written", "done", WorkflowJournal.NODE_KIND_DELEGATION)
        val calls = mutableListOf<String>()
        val result = TeamWorkflowExecutor(
            delegate = { request ->
                calls += request.targetId
                DelegationContract.DelegationResult(request.requestId, true, resultText = "x")
            },
            concurrencyLimiter = AgentConcurrencyLimiter(),
            journal = journal,
        ).execute(
            DelegationContract.TeamWorkflow(listOf(b)),
            "Goal",
            "attempt",
            emptyList(),
            runId = runId,
            takeovers = mapOf("b" to TeamMemberTakeover("b", "assistant-b", "assistant-new")),
        )
        assertFalse(result.success)
        assertTrue(calls.isEmpty())
        assertTrue(result.error.orEmpty().contains("不能转交"))
    }

    @Test
    fun executorRefusesTakeoverWhileNodeWaitsOnUser() = runBlocking {
        val manager = DelegationPauseManager()
        val b = node("b", "assistant-b")
        val executor = TeamWorkflowExecutor(
            delegate = { request ->
                DelegationContract.DelegationResult(request.requestId, true, resultText = "x")
            },
            pauseManager = manager,
            concurrencyLimiter = AgentConcurrencyLimiter(),
        )
        val waiting = async {
            manager.awaitPauseDecision(
                DelegationPauseManager.PauseRequest(
                    requestId = "pause-attempt-b",
                    taskId = "attempt/b",
                    taskTitle = "b",
                    taskDescription = "b",
                    targetType = "assistant",
                    targetName = "assistant-b",
                    reason = "waiting",
                    parentRequestId = "attempt",
                    memberId = "b",
                ),
                DelegationPauseManager.PausePolicy(autoTimeoutSec = 30),
            )
        }
        withTimeout(3_000) {
            manager.activePauses.first { it.containsKey("pause-attempt-b") }
        }
        try {
            val result = executor.execute(
                DelegationContract.TeamWorkflow(listOf(b)),
                "Goal",
                "attempt",
                emptyList(),
                takeovers = mapOf("b" to TeamMemberTakeover("b", "assistant-b", "assistant-new")),
            )
            assertFalse(result.success)
            assertTrue(result.error.orEmpty().contains("等待"))
        } finally {
            waiting.cancel()
        }
    }

    @Test
    fun delegationHistoryPersistsTakeoverRecord() = runBlocking {
        val cipher = object : SecureKeyCipher {
            override suspend fun encrypt(plain: String) = "fixture:$plain"
            override suspend fun decrypt(stored: String) = decryptOrNull(stored).orEmpty()
            override suspend fun decryptOrNull(stored: String): String? =
                stored.takeIf { it.startsWith("fixture:") }?.removePrefix("fixture:")
        }
        val history = TeamDelegationHistory(WorkflowJournal(folder.newFolder(), cipher))
        val record = TeamTakeoverRecord("b", "assistant-b", "assistant-new", "attempt", 123)
        history.saveTakeovers("request-1", listOf(record))
        assertEquals(listOf(record), history.readTakeovers("request-1"))
        assertEquals(emptyList<TeamTakeoverRecord>(), history.readTakeovers("missing"))
    }

    @Test
    fun retryScopeKeepsOldRecordsReadableAndBindsMaterialVersion() {
        val origin = DelegationOrigin(DelegationOrigin.Surface.AGENT, "session", "bot", "turn", "message", "run")
        val oldJson = """{"origin":{"surface":"AGENT","sessionId":"session","assistantId":"bot","turnId":"turn","anchorMessageId":"message","runId":"run","branchId":"message"},"teamRevision":"rev","inputHash":"hash"}"""
        val decoded = AppJson.decodeFromString(TeamRetryScope.serializer(), oldJson)
        assertEquals(TeamRetryScope(origin, "rev", "hash"), decoded)

        val request = DelegationContract.DelegationRequest(
            requestId = "r",
            task = "task",
            targetType = DelegationContract.DelegationRequest.TargetType.TEAM,
            targetId = "team",
            origin = origin,
        )
        val first = TeamRetryScope.from(request, "rev", "task", materialVersion = "m1")
        val second = TeamRetryScope.from(request, "rev", "task", materialVersion = "m2")
        assertNotNull(first)
        assertFalse(first == second)
        assertEquals("m1", first?.materialVersion)
        assertEquals(TeamRetryRevision.authorization(), first?.authorizationScope)
        val derived = checkNotNull(TeamRetryScope.from(request, "rev", "task"))
        assertEquals(TeamRetryRevision.material(), derived.materialVersion)
        assertEquals(TeamRetryRevision.authorization(), derived.authorizationScope)

        val decodedSelection = AppJson.decodeFromString(
            TeamRetrySelection.serializer(),
            """{"sourceRequestId":"s","nodeId":"n"}""",
        )
        assertEquals(TeamRetrySelection("s", "n"), decodedSelection)
        assertNull(decodedSelection.takeoverToAssistantId)
    }

    private fun node(id: String, assistantId: String, vararg dependencies: String) =
        DelegationContract.TeamWorkflowNode(
            id = id,
            assistantId = assistantId,
            name = id,
            taskTemplate = id,
            dependsOn = dependencies.toList(),
        )

    private fun result(
        node: DelegationContract.TeamWorkflowNode,
        success: Boolean = false,
        text: String = "",
        evidence: TeamReplayEvidence? = null,
        code: Int? = null,
        terminal: io.zer0.ai.core.DelegationCallState =
            if (success) io.zer0.ai.core.DelegationCallState.COMPLETED else io.zer0.ai.core.DelegationCallState.FAILED,
    ) = DelegationContract.DelegationResult(
        "source/${node.id}",
        success,
        resultText = text,
        error = "fixture failure".takeUnless { success },
        metadata = DelegationContract.DelegationResult.ResultMetadata(
            assistantId = node.assistantId,
            terminalState = terminal,
            replayEvidence = evidence,
            executionHttpCode = code,
        ),
    )

    private fun outcome(vararg results: DelegationContract.DelegationResult) = DelegationContract.DelegationResult(
        "source",
        false,
        subResults = results.toList(),
        subResultTree = results.map { result ->
            DelegationContract.SubResultNode(
                result.requestId,
                checkNotNull(result.metadata.assistantId),
                "",
                "",
                if (result.success) "success" else "failed",
            )
        },
    )
}
