package io.zer0.muse.data.agentbot

import io.zer0.common.ProcessWriteGate
import io.zer0.muse.tools.TeamRunRecorder

internal data class TeamRunReceipt(val run: TaskRunEntity, val recipientId: String, val steps: List<TaskStepEntity>)

/**
 * 团队工作流账本到 Room 的适配器。
 *
 * 每次团队委派使用独立的合成 taskId 开子运行，节点步骤通过 nodeId/childThreadId
 * 挂回具体团队成员与子线程；父任务只通过 parentTaskId/parentRunId 被引用，
 * 不参与父任务自身的 attempt 序列。
 */
class AgentBotTeamRunRecorder(
    private val repository: AgentBotRepository,
) : TeamRunRecorder {
    private val writeGeneration = ProcessWriteGate.generation

    override suspend fun beginWorkflow(
        parentRequestId: String,
        workflowRunId: String,
        parentTaskId: String,
        parentRunId: String,
        taskRevision: Int,
        teamTask: String,
        nodeCount: Int,
    ): String? {
        if (nodeCount <= 0) return null
        return repository.beginDelegatedRun(
            parentTaskId = parentTaskId,
            parentRunId = parentRunId,
            delegationRequestId = parentRequestId,
            taskRevision = taskRevision,
            teamTask = teamTask,
            expectedGeneration = writeGeneration,
        )?.runId
    }

    override suspend fun beginStep(
        workflowRunId: String,
        nodeId: String,
        nodeIndex: Int,
        assistantId: String,
        task: String,
    ): String? = repository.beginDelegatedStep(
        runId = workflowRunId,
        stepIndex = nodeIndex,
        nodeId = nodeId,
        assigneeBotId = assistantId,
        displayLabel = task,
        expectedGeneration = writeGeneration,
    )?.stepId

    override suspend fun finishStep(
        stepId: String,
        status: String,
        summary: String,
        childThreadId: String,
    ) {
        repository.finishDelegatedStep(
            stepId = stepId,
            status = status,
            summary = summary,
            childThreadId = childThreadId,
            expectedGeneration = writeGeneration,
        )
    }

    override suspend fun finishWorkflow(
        workflowRunId: String,
        status: String,
        summary: String,
        error: String,
    ) {
        repository.finishDelegatedRun(
            runId = workflowRunId,
            status = status,
            summary = summary,
            error = error,
            expectedGeneration = writeGeneration,
        )
    }
}
