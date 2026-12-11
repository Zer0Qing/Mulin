package io.zer0.muse.tools

/**
 * 团队工作流的运行账本出口。
 *
 * 执行器只依赖这个窄接口：节点记录能不能落库不应影响工作流本身的成败，
 * 也不把 tools 层直接绑死到某个 Room 仓储。生产实现见
 * [io.zer0.muse.data.agentbot.AgentBotTeamRunRecorder]。
 */
interface TeamRunRecorder {

    /** 开始一次团队运行，返回可复用的账本 runId；空串表示本次不记账。 */
    suspend fun beginWorkflow(
        parentRequestId: String,
        workflowRunId: String,
        parentTaskId: String,
        parentRunId: String,
        taskRevision: Int,
        teamTask: String,
        nodeCount: Int,
    ): String?

    /** 节点开始，返回步骤 id；null 表示本次不记账。 */
    suspend fun beginStep(
        workflowRunId: String,
        nodeId: String,
        nodeIndex: Int,
        assistantId: String,
        task: String,
    ): String?

    suspend fun finishStep(
        stepId: String,
        status: String,
        summary: String,
        childThreadId: String,
    )

    suspend fun finishWorkflow(
        workflowRunId: String,
        status: String,
        summary: String,
        error: String,
    )
}
