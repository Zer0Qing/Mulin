package io.zer0.muse.tools

import io.zer0.ai.core.DelegationCallState
import io.zer0.common.Hashing
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.workspace.WorkspaceSessionBindingStore
import kotlinx.serialization.Serializable

@Serializable
data class TeamRetrySelection(
    val sourceRequestId: String,
    val nodeId: String,
    /** 非空时表示把选中的明确可重试节点交给另一位成员执行（安全转交）。 */
    val takeoverToAssistantId: String? = null,
)

@Serializable
enum class TeamReplayEvidence { REQUEST_REJECTED, DEPENDENCY_BLOCKED, UNKNOWN }

/**
 * 团队重试 scope 使用的同一套材料与授权修订。
 *
 * 源执行与重试/恢复校验都从这里取值，避免两边各自拼字符串产生漂移。
 * 修订值变化时旧 scope 自然失配，从而拒绝复用。
 */
internal object TeamRetryRevision {
    fun material(): String = WorkspaceSessionBindingStore.scopeChanges.value.toString()

    fun authorization(): String = "${DelegationPermission.changesFlow.value}:${ProcessWriteGate.generation}"
}

@Serializable
internal data class TeamRetryScope(
    val origin: DelegationOrigin,
    val teamRevision: String,
    val inputHash: String,
    val materialVersion: String = "",
    val authorizationScope: String = "",
) {
    companion object {
        fun from(
            request: DelegationContract.DelegationRequest,
            teamRevision: String,
            task: String,
            materialVersion: String = TeamRetryRevision.material(),
            authorizationScope: String = TeamRetryRevision.authorization(),
        ): TeamRetryScope? {
            val origin = request.origin ?: return null
            val input = buildString {
                append(Hashing.sha256Hex(task))
                request.contextMessages.forEach {
                    append(it.role.name)
                    append(Hashing.sha256Hex(it.content))
                }
                request.attachments.forEach { append(Hashing.sha256Hex(it)) }
            }
            return TeamRetryScope(
                origin.copy(runId = ""),
                teamRevision,
                Hashing.sha256Hex(input),
                materialVersion,
                authorizationScope,
            )
        }
    }
}

internal data class TeamReusedMember(
    val result: DelegationContract.DelegationResult,
    val status: String,
)

/** 把一个未执行的团队节点交给另一位成员执行。 */
@Serializable
data class TeamMemberTakeover(
    val nodeId: String,
    val fromAssistantId: String,
    val toAssistantId: String,
)

/** 团队重试与安全转交的计划；[reusedMembers] 原样保留不需要重跑的节点。 */
internal data class TeamRetryPlan(
    val reusedMembers: Map<String, TeamReusedMember>,
    val takeovers: Map<String, TeamMemberTakeover>,
)

@Serializable
internal data class TeamTakeoverRecord(
    val nodeId: String,
    val fromAssistantId: String,
    val toAssistantId: String,
    val attemptId: String,
    val recordedAt: Long = System.currentTimeMillis(),
)

private val TAKEOVER_DENIED_TERMINAL_STATES = setOf(
    DelegationCallState.AWAITING_APPROVAL,
    DelegationCallState.RUNNING,
    DelegationCallState.COMPLETED,
    DelegationCallState.REJECTED,
    DelegationCallState.APPROVAL_FAILED,
    DelegationCallState.CANCELLED,
    DelegationCallState.TIMED_OUT,
    DelegationCallState.POLICY_BLOCKED,
)

internal fun selectTeamRetry(
    nodes: List<DelegationContract.TeamWorkflowNode>,
    source: DelegationContract.DelegationResult,
    selection: TeamRetrySelection,
): Map<String, TeamReusedMember>? {
    if (selection.takeoverToAssistantId != null) return null
    return planTeamRetry(nodes, source, selection)?.reusedMembers
}

/**
 * 计算明确可重试的未执行节点与安全转交。
 *
 * 保留现有的保守边界：只有 HTTP 400 明确拒绝、未执行过的节点可以被选中，
 * 依赖被阻塞的节点随上游一起重跑；等待用户、审批、已取消、超时、已完成或
 * 执行结果未知的节点既不能重试也不能转交。
 */
internal fun planTeamRetry(
    nodes: List<DelegationContract.TeamWorkflowNode>,
    source: DelegationContract.DelegationResult,
    selection: TeamRetrySelection,
    awaitingUser: Set<String> = emptySet(),
    authorizedTarget: (String) -> Boolean = { true },
): TeamRetryPlan? {
    if (source.requestId != selection.sourceRequestId || source.success || nodes.isEmpty()) return null
    val sourceNodes = source.subResultTree.orEmpty().associateBy { it.requestId }
    val outcomes = source.subResults.associateBy { it.requestId }
    if (outcomes.size != nodes.size || sourceNodes.size != nodes.size) return null
    val previous = LinkedHashMap<String, TeamReusedMember>()
    for (node in nodes) {
        val key = TeamReplyKey.nodeRequest(source.requestId, node.id)
        val entry = outcomes[key] ?: return null
        val descriptor = sourceNodes[key] ?: return null
        if (descriptor.assistantId != node.assistantId || previous.put(node.id, TeamReusedMember(entry, descriptor.status)) != null) return null
    }
    val selected = previous[selection.nodeId] ?: return null
    if (selected.status != "failed" || selected.result.metadata.replayEvidence != TeamReplayEvidence.REQUEST_REJECTED ||
        selected.result.metadata.executionHttpCode != 400 ||
        selected.result.metadata.terminalState?.let { it in TAKEOVER_DENIED_TERMINAL_STATES } == true
    ) return null

    val retry = mutableSetOf(selection.nodeId)
    do {
        val unblocked = nodes.filter { node ->
            previous.getValue(node.id).result.metadata.replayEvidence == TeamReplayEvidence.DEPENDENCY_BLOCKED &&
                node.id !in retry && node.dependsOn.any(retry::contains) &&
                node.dependsOn.all { it in retry || previous[it]?.status == "success" }
        }
        retry += unblocked.map { it.id }
    } while (unblocked.isNotEmpty())
    val reused = previous - retry

    val target = selection.takeoverToAssistantId ?: return TeamRetryPlan(reused, emptyMap())
    val node = nodes.first { it.id == selection.nodeId }
    if (selection.nodeId in awaitingUser) return null
    if (target.isBlank() || target == node.assistantId) return null
    if (!authorizedTarget(target)) return null
    for (id in retry) {
        val prior = previous.getValue(id).result
        val evidence = prior.metadata.replayEvidence
        // 只有确认未执行的节点可以转交；已完成写入、等待用户或审批、结果未知都不行。
        if (evidence != TeamReplayEvidence.REQUEST_REJECTED && evidence != TeamReplayEvidence.DEPENDENCY_BLOCKED) return null
        if (prior.metadata.terminalState?.let { it in TAKEOVER_DENIED_TERMINAL_STATES } == true) return null
        if (id in awaitingUser) return null
    }
    return TeamRetryPlan(
        reused,
        mapOf(selection.nodeId to TeamMemberTakeover(selection.nodeId, node.assistantId, target)),
    )
}

internal fun executionNodes(
    workflow: DelegationContract.TeamWorkflow,
    members: List<String>,
    task: String,
): List<DelegationContract.TeamWorkflowNode> = workflow.nodes.ifEmpty {
    members.mapIndexed { index, assistantId ->
        DelegationContract.TeamWorkflowNode("step-$index", assistantId, "团队步骤 $index", task)
    }
}
