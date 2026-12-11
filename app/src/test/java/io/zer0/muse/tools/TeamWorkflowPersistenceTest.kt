package io.zer0.muse.tools

import io.zer0.muse.data.agentbot.StepExecutionStatus
import io.zer0.muse.data.agentbot.TaskRunStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TeamWorkflowPersistenceTest {

    @Test
    fun memberCancellationRejectsLateSuccessWhilePreservingSiblingResult() = runBlocking {
        val recorder = RecordingRecorder()
        val pauses = DelegationPauseManager()
        val executor = TeamWorkflowExecutor(
            delegate = { request ->
                if (request.targetId == "assistant-b") pauses.cancelDelegation(request.requestId)
                DelegationContract.DelegationResult(request.requestId, true, resultText = request.targetId)
            },
            pauseManager = pauses,
            concurrencyLimiter = AgentConcurrencyLimiter(),
            teamRunRecorder = recorder,
        )
        val result = executor.execute(
            workflow = DelegationContract.TeamWorkflow(listOf(node("first", "assistant-a"), node("second", "assistant-b"))),
            teamTask = "check results",
            parentRequestId = "team-member-cancel",
            teamMembers = emptyList(),
        )
        assertFalse(result.success)
        assertEquals(listOf("assistant-a"), result.subResults.filter { it.success }.map { it.resultText })
        assertEquals(StepExecutionStatus.SUCCEEDED, recorder.steps["step-0"]?.status)
        assertEquals(StepExecutionStatus.CANCELLED, recorder.steps["step-1"]?.status)
    }

    @Test
    fun successfulWorkflowRecordsParentRunAndChildThread() = runBlocking {
        val recorder = RecordingRecorder()
        val executor = TeamWorkflowExecutor(
            delegate = { request ->
                DelegationContract.DelegationResult(
                    requestId = request.requestId,
                    success = true,
                    resultText = "ok",
                    threadId = "thread-${request.requestId.substringAfterLast('/')}",
                )
            },
            concurrencyLimiter = AgentConcurrencyLimiter(),
            teamRunRecorder = recorder,
        )

        val result = executor.execute(
            workflow = DelegationContract.TeamWorkflow(
                nodes = listOf(node("writer", "assistant-writer"), node("reviewer", "assistant-reviewer")),
            ),
            teamTask = "write and review",
            parentRequestId = "team-ok",
            teamMembers = emptyList(),
            parentTaskId = "task-1",
            parentRunId = "run-parent-1",
            taskRevision = 7,
        )

        assertTrue(result.success)
        assertEquals("task-1", recorder.parentTaskId)
        assertEquals("run-parent-1", recorder.parentRunId)
        assertEquals(7, recorder.taskRevision)
        assertEquals(TaskRunStatus.COMPLETED, recorder.finalStatus)
        assertEquals(StepExecutionStatus.SUCCEEDED, recorder.steps["step-0"]?.status)
        assertEquals(StepExecutionStatus.SUCCEEDED, recorder.steps["step-1"]?.status)
        assertEquals("thread-writer", recorder.steps["step-0"]?.childThreadId)
        assertEquals("thread-reviewer", recorder.steps["step-1"]?.childThreadId)
    }

    @Test
    fun cancellationAfterFirstNodeStopsNextNodeAndMarksRunCancelled() = runBlocking {
        val recorder = RecordingRecorder()
        val pauseManager = DelegationPauseManager()
        val calls = mutableListOf<String>()
        val executor = TeamWorkflowExecutor(
            delegate = { request ->
                calls += request.requestId
                if (calls.size == 1) pauseManager.cancelDelegation("team-cancel")
                DelegationContract.DelegationResult(
                    requestId = request.requestId,
                    success = true,
                    resultText = "first done",
                )
            },
            pauseManager = pauseManager,
            concurrencyLimiter = AgentConcurrencyLimiter(),
            teamRunRecorder = recorder,
        )

        val result = executor.execute(
            workflow = DelegationContract.TeamWorkflow(
                nodes = listOf(node("first", "assistant-a"), node("second", "assistant-b")),
            ),
            teamTask = "cancel after first",
            parentRequestId = "team-cancel",
            teamMembers = emptyList(),
            parentTaskId = "task-cancel",
            parentRunId = "run-cancel",
            taskRevision = 1,
        )

        assertFalse(result.success)
        assertEquals(listOf("team-cancel/first"), calls)
        assertTrue(result.error.orEmpty().contains("取消"))
        assertEquals(TaskRunStatus.CANCELLED, recorder.finalStatus)
    }

    private fun node(id: String, assistantId: String) = DelegationContract.TeamWorkflowNode(
        id = id,
        assistantId = assistantId,
        name = id,
        taskTemplate = id,
    )

    private data class StepRecord(
        val nodeId: String,
        var status: String = StepExecutionStatus.RUNNING,
        var childThreadId: String = "",
    )

    private class RecordingRecorder : TeamRunRecorder {
        var parentTaskId: String = ""
        var parentRunId: String = ""
        var taskRevision: Int = 0
        var finalStatus: String = ""
        val steps = linkedMapOf<String, StepRecord>()

        override suspend fun beginWorkflow(
            parentRequestId: String,
            workflowRunId: String,
            parentTaskId: String,
            parentRunId: String,
            taskRevision: Int,
            teamTask: String,
            nodeCount: Int,
        ): String {
            this.parentTaskId = parentTaskId
            this.parentRunId = parentRunId
            this.taskRevision = taskRevision
            return "recorded-run"
        }

        override suspend fun beginStep(
            workflowRunId: String,
            nodeId: String,
            nodeIndex: Int,
            assistantId: String,
            task: String,
        ): String {
            val id = "step-$nodeIndex"
            steps[id] = StepRecord(nodeId = nodeId)
            return id
        }

        override suspend fun finishStep(
            stepId: String,
            status: String,
            summary: String,
            childThreadId: String,
        ) {
            steps[stepId]?.let {
                it.status = status
                it.childThreadId = childThreadId
            }
        }

        override suspend fun finishWorkflow(
            workflowRunId: String,
            status: String,
            summary: String,
            error: String,
        ) {
            finalStatus = status
        }
    }
}
