package io.zer0.muse.tools

import io.mockk.coEvery
import io.mockk.mockk
import io.zer0.ai.core.DelegationCallState
import io.zer0.muse.data.SecureKeyCipher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TeamMemberRetryTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun retryReusesIndependentSuccessAndOnlyUnlocksPreviouslyBlockedDescendants() = runBlocking {
        val research = node("research")
        val review = node("review", "research")
        val draft = node("draft", "review")
        val uncertain = node("uncertain")
        val held = node("held", "draft", "uncertain")
        val nodes = listOf(research, review, draft, uncertain, held)
        val source = outcome(
            result(research, success = true, text = "Original research"),
            result(review, evidence = TeamReplayEvidence.REQUEST_REJECTED, code = 400),
            result(draft, evidence = TeamReplayEvidence.DEPENDENCY_BLOCKED),
            result(uncertain, evidence = TeamReplayEvidence.UNKNOWN),
            result(held, evidence = TeamReplayEvidence.DEPENDENCY_BLOCKED),
        )
        val reused = checkNotNull(selectTeamRetry(nodes, source, TeamRetrySelection("source", review.id)))
        assertEquals(setOf(research.id, uncertain.id, held.id), reused.keys)
        val calls = mutableListOf<Pair<String, String>>()
        val result = TeamWorkflowExecutor(
            delegate = { call ->
                calls += call.targetId to call.task
                DelegationContract.DelegationResult(call.requestId, success = true, resultText = "New ${call.targetId}")
            },
            concurrencyLimiter = AgentConcurrencyLimiter(),
        ).execute(
            DelegationContract.TeamWorkflow(nodes),
            "Goal",
            "attempt",
            emptyList(),
            reusedMembers = reused,
        )
        assertEquals(listOf("review", "draft"), calls.map { it.first })
        assertTrue("Original research" in calls.first().second)
        assertTrue("New review" in calls.last().second)
        assertEquals("Original research", result.subResults.first().resultText)
        assertFalse(result.success)
    }

    @Test
    fun approvalRefusalsTimeoutsAndMismatchedDefinitionsCannotBeRetried() {
        val review = node("review")
        val selection = TeamRetrySelection("source", "review")
        for (terminal in listOf(DelegationCallState.REJECTED, DelegationCallState.TIMED_OUT, DelegationCallState.CANCELLED)) {
            val refused = result(review, terminal = terminal, evidence = TeamReplayEvidence.UNKNOWN)
            assertNull(selectTeamRetry(listOf(review), outcome(refused), selection))
        }
        val rejected = result(review, evidence = TeamReplayEvidence.REQUEST_REJECTED, code = 400)
        assertNull(selectTeamRetry(listOf(review.copy(assistantId = "another")), outcome(rejected), selection))
        assertNull(selectTeamRetry(listOf(review), outcome(rejected), selection.copy(sourceRequestId = "another")))
    }

    @Test
    fun concurrentSelectionsCannotConsumeTheSameSourceTwice() = runBlocking {
        val cipher = mockk<SecureKeyCipher>()
        coEvery { cipher.encrypt(any()) } answers { "protected:" + firstArg<String>() }
        val journal = WorkflowJournal(folder.newFolder(), cipher)
        val history = TeamDelegationHistory(journal)
        val attempts = listOf("review", "research").map { node ->
            async { history.claimRetry(TeamRetrySelection("original", node), "attempt-$node") }
        }.awaitAll()
        assertEquals(1, attempts.count { it })
        assertFalse(TeamDelegationHistory(journal).claimRetry(TeamRetrySelection("original", "review"), "later"))
    }

    @Test
    fun comparisonRejectsAQuoteThatExistsOnlyInTheRedactedWirePreview() {
        val mine = TeamReplyExcerpt(
            "research",
            "Research",
            "Account [redacted] reports 42",
            originalText = "Account fixture-value reports 42",
        )
        val other = TeamReplyExcerpt("verify", "Review", "Verified 42")
        val raw = """{"findings":[{"kind":"AGREEMENT","summary":"They agree","sources":[
            {"reply":1,"text":"Account [redacted]"},{"reply":2,"text":"Verified 42"}]}]}"""
        assertNull(TeamReplyComparison.decode(raw, listOf(mine, other)))
        assertTrue(TeamReplyComparison.decode(raw.replace("Account [redacted]", "reports 42"), listOf(mine, other)) != null)
    }

    @Test
    fun scopedMemberStopCancelsTheActualCallAndPreservesTheOtherResult() = runBlocking {
        val manager = DelegationPauseManager()
        val original = DelegationOrigin(
            DelegationOrigin.Surface.GROUP,
            "room",
            turnId = "turn",
            anchorMessageId = "input",
            runId = "attempt",
        )
        val started = CompletableDeferred<Unit>()
        val aborted = CompletableDeferred<Unit>()
        val executor = TeamWorkflowExecutor(
            delegate = { call ->
                if (call.targetId == "review") {
                    started.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        aborted.complete(Unit)
                    }
                }
                DelegationContract.DelegationResult(call.requestId, success = true, resultText = "Original research")
            },
            pauseManager = manager,
            origin = original,
            concurrencyLimiter = AgentConcurrencyLimiter(),
        )
        val nodes = listOf("research", "review").map {
            node(it).copy(mode = DelegationContract.TeamWorkflowNode.Mode.PARALLEL)
        }
        withTimeout(3_000) {
            val running = async {
                executor.execute(DelegationContract.TeamWorkflow(nodes), "Goal", "attempt", emptyList())
            }
            started.await()
            assertFalse(manager.cancelActiveTeamMember("attempt/review", original.copy(sessionId = "other")))
            assertTrue(manager.cancelActiveTeamMember("attempt/review", original))
            assertFalse(manager.cancelActiveTeamMember("attempt/review", original))
            aborted.await()
            val outcome = running.await()
            assertFalse(outcome.success)
            assertTrue(outcome.hasSuccessfulMembers)
            assertEquals("Original research", outcome.subResults.first().resultText)
            assertEquals("cancelled", outcome.subResultTree?.last()?.status)
            assertEquals(null, outcome.subResults.last().metadata.replayEvidence)
        }
    }

    @Test
    fun mixedModesOnlyOverlapAdjacentParallelMembers() = runBlocking {
        val parallelReady = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val started = mutableListOf<String>()
        val executor = TeamWorkflowExecutor(
            delegate = { call ->
                started += call.targetId
                if (call.targetId == "b") parallelReady.complete(Unit)
                if (call.targetId == "a") release.await()
                DelegationContract.DelegationResult(call.requestId, success = true, resultText = call.targetId)
            },
            concurrencyLimiter = AgentConcurrencyLimiter(),
        )
        val parallel = DelegationContract.TeamWorkflowNode.Mode.PARALLEL
        val nodes =
            listOf(node("a").copy(mode = parallel), node("b").copy(mode = parallel), node("serial"), node("last").copy(mode = parallel))
        withTimeout(3_000) {
            val scheduled = async {
                executor.execute(DelegationContract.TeamWorkflow(nodes), "Goal", "attempt", emptyList())
            }
            parallelReady.await()
            assertEquals(listOf("a", "b"), started)
            release.complete(Unit)
            assertTrue(scheduled.await().success)
            assertEquals(listOf("a", "b", "serial", "last"), started)
        }
    }

    private fun node(id: String, vararg dependencies: String) =
        DelegationContract.TeamWorkflowNode(id, id, dependsOn = dependencies.toList())

    private fun result(
        node: DelegationContract.TeamWorkflowNode,
        success: Boolean = false,
        text: String = "",
        evidence: TeamReplayEvidence? = null,
        code: Int? = null,
        terminal: DelegationCallState = if (success) DelegationCallState.COMPLETED else DelegationCallState.FAILED,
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
