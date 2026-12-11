package io.zer0.muse.tools

import io.zer0.common.Hashing
import kotlinx.serialization.Serializable

@Serializable
data class TeamRetrySelection(val sourceRequestId: String, val nodeId: String)

@Serializable
enum class TeamReplayEvidence { REQUEST_REJECTED, DEPENDENCY_BLOCKED, UNKNOWN }

@Serializable
internal data class TeamRetryScope(
    val origin: DelegationOrigin,
    val teamRevision: String,
    val inputHash: String,
) {
    companion object {
        fun from(request: DelegationContract.DelegationRequest, teamRevision: String, task: String): TeamRetryScope? {
            val origin = request.origin ?: return null
            val input = buildString {
                append(Hashing.sha256Hex(task))
                request.contextMessages.forEach {
                    append(it.role.name)
                    append(Hashing.sha256Hex(it.content))
                }
                request.attachments.forEach { append(Hashing.sha256Hex(it)) }
            }
            return TeamRetryScope(origin.copy(runId = ""), teamRevision, Hashing.sha256Hex(input))
        }
    }
}

internal data class TeamReusedMember(
    val result: DelegationContract.DelegationResult,
    val status: String,
)

internal fun selectTeamRetry(
    nodes: List<DelegationContract.TeamWorkflowNode>,
    source: DelegationContract.DelegationResult,
    selection: TeamRetrySelection,
): Map<String, TeamReusedMember>? {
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
        selected.result.metadata.executionHttpCode != 400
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
    return previous - retry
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
