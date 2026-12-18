package io.zer0.muse.tools

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TeamWorkflowResumeTest {

    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun changedDependencyTailInvalidatesOnlyDependentNodeAndReusesIndependentNode() = runBlocking {
        val journal = WorkflowJournal(folder.newFolder())
        val workflow = DelegationContract.TeamWorkflow(
            nodes = listOf(
                node("a"),
                node("c"),
                node("b", dependsOn = listOf("a")),
            ),
        )
        val tailOne = "A-prefix-" + "x".repeat(2200) + "-tail-one"
        val tailTwo = "A-prefix-" + "x".repeat(2200) + "-tail-two"
        fun executor(calls: MutableList<String>, aResult: String): TeamWorkflowExecutor = TeamWorkflowExecutor(
            delegate = { request ->
                val nodeId = request.requestId.substringAfterLast('/')
                calls += nodeId
                val text = when (nodeId) {
                    "a" -> aResult
                    "b" -> "B saw ${request.task.length}:${request.task.contains(aResult.take(2000))}"
                    else -> "C original"
                }
                DelegationContract.DelegationResult(request.requestId, true, resultText = text)
            },
            concurrencyLimiter = AgentConcurrencyLimiter(),
            journal = journal,
        )

        val firstCalls = mutableListOf<String>()
        val first = executor(firstCalls, tailOne).execute(
            workflow,
            "goal",
            "resume-tail",
            emptyList(),
            runId = "resume-tail",
            nodeMaterialVersions = mapOf("a" to "v1", "c" to "v1"),
        )
        assertTrue(first.success)
        assertEquals(listOf("a", "c", "b"), firstCalls)

        // 只改 a 的后半段材料（截断 2000 字符后的部分不同）；独立分支 c 继续复用。
        val resumedCalls = mutableListOf<String>()
        val resumed = executor(resumedCalls, tailTwo).execute(
            workflow,
            "goal",
            "resume-tail",
            emptyList(),
            runId = "resume-tail",
            resume = true,
            nodeMaterialVersions = mapOf("a" to "v2", "c" to "v1"),
        )
        assertTrue(resumed.success)
        assertEquals(listOf("a", "b"), resumedCalls)
        assertEquals("C original", resumed.subResults.single { it.requestId == "resume-tail/c" }.resultText)
        assertEquals(tailTwo, resumed.subResults.single { it.requestId == "resume-tail/a" }.resultText)
        assertTrue(resumed.subResults.single { it.requestId == "resume-tail/b" }.resultText.startsWith("B saw"))
    }

    @Test
    fun legacyJournalEntryRemainsReadableAndReusable() = runBlocking {
        val journal = WorkflowJournal(folder.newFolder())
        val runId = "legacy-run"
        val workflow = DelegationContract.TeamWorkflow(listOf(node("only")))
        // 旧格式：没有 evidence 字段，key 由旧公式（截断文本）算出。
        val legacyTask = "## 用户目标\nlegacy goal\n\n## 本步骤分工\nonly"
        val legacyKey = journal.computeKey(legacyTask, "only|assistant-only|only")
        journal.pathOf(runId).writeText(
            """{"nodeSeq":0,"key":"$legacyKey","result":"old result","status":"done","nodeKind":"delegation","ts":1,"checkpointId":"legacy"}""" + "\n",
        )
        val calls = mutableListOf<String>()
        val result = TeamWorkflowExecutor(
            delegate = { request ->
                calls += request.requestId
                DelegationContract.DelegationResult(request.requestId, true, resultText = "new")
            },
            concurrencyLimiter = AgentConcurrencyLimiter(),
            journal = journal,
        ).execute(workflow, "legacy goal", "legacy", emptyList(), runId = runId, resume = true)

        assertTrue(calls.isEmpty())
        assertTrue(result.success)
        assertEquals("old result", result.subResults.single().resultText)
        assertEquals(null, journal.load(runId).getValue(0).evidence)
    }

    @Test
    fun automationWorkflowKeepsContiguousPrefixResumePolicy() = runBlocking {
        val journal = WorkflowJournal(folder.newFolder())
        val runId = "automation-policy"
        journal.recordRequired(runId, 0, "key0", "zero", "done", WorkflowJournal.NODE_KIND_TOOL_ONLY)
        journal.recordRequired(runId, 1, "key1", "one", "done", WorkflowJournal.NODE_KIND_TOOL_ONLY)
        journal.recordRequired(runId, 2, "key2", "two", "done", WorkflowJournal.NODE_KIND_TOOL_ONLY)

        val resumed = journal.resumeFromEntries(
            journal.load(runId),
            mapOf(0 to "key0", 1 to "changed", 2 to "key2"),
        )

        assertEquals(1, resumed.resumeFromSeq)
        assertEquals(setOf(0), resumed.cached.keys)
    }

    @Test
    fun failedDelegationEntryWithUnknownOutcomeIsNotReplayed() = runBlocking {
        val journal = WorkflowJournal(folder.newFolder())
        val runId = "refuse-replay"
        val workflow = DelegationContract.TeamWorkflow(
            listOf(node("a"), node("c"), node("b", dependsOn = listOf("a"))),
        )
        val firstCalls = mutableListOf<String>()
        val first = TeamWorkflowExecutor(
            delegate = { request ->
                val nodeId = request.requestId.substringAfterLast('/')
                firstCalls += nodeId
                if (nodeId == "b") {
                    DelegationContract.DelegationResult(
                        request.requestId,
                        success = false,
                        error = "timeout",
                        metadata = DelegationContract.DelegationResult.ResultMetadata(
                            replayEvidence = TeamReplayEvidence.UNKNOWN,
                            terminalState = io.zer0.ai.core.DelegationCallState.TIMED_OUT,
                        ),
                    )
                } else {
                    DelegationContract.DelegationResult(request.requestId, true, resultText = nodeId)
                }
            },
            concurrencyLimiter = AgentConcurrencyLimiter(),
            journal = journal,
        ).execute(workflow, "goal", "refuse", emptyList(), runId = runId)
        assertFalse(first.success)
        assertEquals(listOf("a", "c", "b"), firstCalls)

        val resumedCalls = mutableListOf<String>()
        val resumed = TeamWorkflowExecutor(
            delegate = { request ->
                resumedCalls += request.requestId.substringAfterLast('/')
                DelegationContract.DelegationResult(request.requestId, true, resultText = "replayed")
            },
            concurrencyLimiter = AgentConcurrencyLimiter(),
            journal = journal,
        ).execute(workflow, "goal", "refuse", emptyList(), runId = runId, resume = true)

        assertFalse(resumed.success)
        assertTrue("unknown failed node must not be replayed", resumedCalls.isEmpty())
        val refused = resumed.subResults.single { it.requestId == "refuse/b" }
        assertFalse(refused.success)
        assertEquals(TeamReplayEvidence.UNKNOWN, refused.metadata.replayEvidence)
        assertEquals("c", resumed.subResults.single { it.requestId == "refuse/c" }.resultText)
    }

    @Test
    fun explicitlyRejectedDelegationEntryIsRetriedOnResume() = runBlocking {
        val journal = WorkflowJournal(folder.newFolder())
        val runId = "retry-rejected"
        val workflow = DelegationContract.TeamWorkflow(listOf(node("a"), node("b", dependsOn = listOf("a"))))
        val firstCalls = mutableListOf<String>()
        TeamWorkflowExecutor(
            delegate = { request ->
                val nodeId = request.requestId.substringAfterLast('/')
                firstCalls += nodeId
                if (nodeId == "b") {
                    DelegationContract.DelegationResult(
                        request.requestId,
                        success = false,
                        error = "bad request",
                        metadata = DelegationContract.DelegationResult.ResultMetadata(
                            executionHttpCode = 400,
                            replayEvidence = TeamReplayEvidence.REQUEST_REJECTED,
                            terminalState = io.zer0.ai.core.DelegationCallState.FAILED,
                        ),
                    )
                } else {
                    DelegationContract.DelegationResult(request.requestId, true, resultText = "a-done")
                }
            },
            concurrencyLimiter = AgentConcurrencyLimiter(),
            journal = journal,
        ).execute(workflow, "goal", "retry-rejected", emptyList(), runId = runId)
        assertEquals(listOf("a", "b"), firstCalls)

        val resumedCalls = mutableListOf<String>()
        val resumed = TeamWorkflowExecutor(
            delegate = { request ->
                resumedCalls += request.requestId.substringAfterLast('/')
                DelegationContract.DelegationResult(request.requestId, true, resultText = "b-done")
            },
            concurrencyLimiter = AgentConcurrencyLimiter(),
            journal = journal,
        ).execute(workflow, "goal", "retry-rejected", emptyList(), runId = runId, resume = true)

        assertTrue(resumed.success)
        assertEquals(listOf("b"), resumedCalls)
        assertEquals("b-done", resumed.subResults.last().resultText)
    }

    @Test
    fun startedWithoutFinishRefusesReplayEvenWhenKeyChanges() = runBlocking {
        val journal = WorkflowJournal(folder.newFolder())
        val runId = "started-unknown"
        val workflow = DelegationContract.TeamWorkflow(listOf(node("a"), node("b")))
        val cancellation = try {
            TeamWorkflowExecutor(
                delegate = { request ->
                    val nodeId = request.requestId.substringAfterLast('/')
                    if (nodeId == "b") throw kotlinx.coroutines.CancellationException("simulated process death")
                    DelegationContract.DelegationResult(request.requestId, true, resultText = "a-done")
                },
                concurrencyLimiter = AgentConcurrencyLimiter(),
                journal = journal,
            ).execute(workflow, "goal", "started", emptyList(), runId = runId)
            null
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            // 模拟进程在成员执行中途终止
            cancelled
        }
        assertTrue(
            "成员执行中途终止必须传播取消异常",
            cancellation is kotlinx.coroutines.CancellationException,
        )
        assertEquals("started", journal.load(runId).getValue(1).status)

        val resumedCalls = mutableListOf<String>()
        val resumed = TeamWorkflowExecutor(
            delegate = { request ->
                resumedCalls += request.requestId.substringAfterLast('/')
                DelegationContract.DelegationResult(request.requestId, true, resultText = "replayed")
            },
            concurrencyLimiter = AgentConcurrencyLimiter(),
            journal = journal,
        ).execute(
            workflow, "goal", "started", emptyList(),
            runId = runId, resume = true, nodeMaterialVersions = mapOf("b" to "v2"),
        )
        assertTrue(resumedCalls.isEmpty())
        assertFalse(resumed.success)
        val refused = resumed.subResults.single { it.requestId == "started/b" }
        assertFalse(refused.success)
        assertEquals(TeamReplayEvidence.UNKNOWN, refused.metadata.replayEvidence)
    }

    @Test
    fun legacyRecordWithUntrackedInputsIsNotReusedAndLegacyUnknownIsRefused() = runBlocking {
        val journal = WorkflowJournal(folder.newFolder())
        val workflow = DelegationContract.TeamWorkflow(listOf(node("only")))
        val legacyTask = "## 用户目标\nlegacy goal\n\n## 本步骤分工\nonly"
        val legacyKey = journal.computeKey(legacyTask, "only|assistant-only|only")

        val runId = "legacy-material"
        journal.pathOf(runId).writeText(
            """{"nodeSeq":0,"key":"$legacyKey","result":"old result","status":"done","nodeKind":"delegation","ts":1,"checkpointId":"legacy"}""" + "\n",
        )
        val calls = mutableListOf<String>()
        TeamWorkflowExecutor(
            delegate = { request ->
                calls += request.requestId
                DelegationContract.DelegationResult(request.requestId, true, resultText = "fresh")
            },
            concurrencyLimiter = AgentConcurrencyLimiter(),
            journal = journal,
        ).execute(
            workflow, "legacy goal", "legacy", emptyList(),
            runId = runId, resume = true, materialVersion = "m1",
        )
        assertEquals(listOf("legacy/only"), calls)

        val failedRunId = "legacy-failed"
        journal.pathOf(failedRunId).writeText(
            """{"nodeSeq":0,"key":"$legacyKey","result":"","status":"failed","nodeKind":"delegation","ts":1}""" + "\n",
        )
        val refusedCalls = mutableListOf<String>()
        val refused = TeamWorkflowExecutor(
            delegate = { request ->
                refusedCalls += request.requestId
                DelegationContract.DelegationResult(request.requestId, true, resultText = "fresh")
            },
            concurrencyLimiter = AgentConcurrencyLimiter(),
            journal = journal,
        ).execute(
            workflow, "legacy goal", "legacy", emptyList(),
            runId = failedRunId, resume = true, materialVersion = "m2",
        )
        assertTrue(refusedCalls.isEmpty())
        assertFalse(refused.success)
        assertEquals(TeamReplayEvidence.UNKNOWN, refused.subResults.single().metadata.replayEvidence)
    }

    @Test
    fun unrecognizedCompletedRecordIsNotReplayedForOrdinaryNode() {
        val node = node("a")
        val unknownKind = WorkflowJournal.Entry(0, "k", "done", "done", WorkflowJournal.NODE_KIND_SENSITIVE_TOOL, 1)
        assertTrue(TeamWorkflowResume.decide(node, unknownKind, "k", null) is TeamCheckpointDecision.RefuseReplay)

        val legacy = WorkflowJournal.Entry(0, "old", "r", "done", WorkflowJournal.NODE_KIND_DELEGATION, 1)
        assertTrue(
            TeamWorkflowResume.decide(node, legacy, "new", "old", legacySafe = true) is TeamCheckpointDecision.Reuse,
        )
        assertEquals(
            TeamCheckpointDecision.Execute(null),
            TeamWorkflowResume.decide(node, legacy, "new", "old", legacySafe = false),
        )

        val started = WorkflowJournal.Entry(0, "old", "", "started", WorkflowJournal.NODE_KIND_DELEGATION, 1)
        assertTrue(TeamWorkflowResume.decide(node, started, "new", null) is TeamCheckpointDecision.RefuseReplay)

        val mismatch = WorkflowJournal.Entry(0, "other", "r", "done", WorkflowJournal.NODE_KIND_DELEGATION, 1)
        assertEquals(TeamCheckpointDecision.Execute(null), TeamWorkflowResume.decide(node, mismatch, "new", "old"))
    }

    @Test
    fun checkpointKeyBindsFullDependencyDigestContextAndAuthorizationScope() {
        val node = node("b", dependsOn = listOf("a"))
        val dependency = DelegationContract.DelegationResult(
            "p/a",
            true,
            resultText = "prefix-" + "x".repeat(2000) + "-one",
        )
        val changedTail = dependency.copy(resultText = "prefix-" + "x".repeat(2000) + "-two")
        fun binding(
            dep: DelegationContract.DelegationResult,
            authorization: String,
            context: List<UIMessage> = emptyList(),
        ) = TeamNodeCheckpointBinding(
            node = node,
            effectiveAssistantId = "assistant-b",
            teamTask = "goal",
            context = context,
            dependencies = mapOf("a" to dep),
            materialVersion = "",
            authorizationScope = authorization,
            origin = null,
            callerAssistantId = null,
        )
        val base = TeamWorkflowCheckpoint.key(binding(dependency, "r1"))
        assertEquals(base, TeamWorkflowCheckpoint.key(binding(dependency.copy(), "r1")))
        assertTrue(base != TeamWorkflowCheckpoint.key(binding(changedTail, "r1")))
        assertTrue(base != TeamWorkflowCheckpoint.key(binding(dependency, "r2")))
        assertTrue(
            base != TeamWorkflowCheckpoint.key(
                binding(dependency, "r1", listOf(UIMessage(role = MessageRole.USER, content = "new context"))),
            ),
        )
    }

    private fun node(
        id: String,
        assistantId: String = "assistant-$id",
        dependsOn: List<String> = emptyList(),
    ): DelegationContract.TeamWorkflowNode = DelegationContract.TeamWorkflowNode(
        id = id,
        assistantId = assistantId,
        name = id,
        taskTemplate = id,
        dependsOn = dependsOn,
    )
}
