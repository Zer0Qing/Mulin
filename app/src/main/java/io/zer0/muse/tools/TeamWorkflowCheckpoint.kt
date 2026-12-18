package io.zer0.muse.tools

import io.zer0.ai.core.UIMessage
import io.zer0.common.Hashing

/** 一次团队运行绑定的材料版本与授权作用域。 */
internal data class TeamCheckpointScope(
    val materialVersion: String = "",
    val nodeMaterialVersions: Map<String, String> = emptyMap(),
    val authorizationScope: String = "",
) {
    fun materialVersionFor(nodeId: String): String = nodeMaterialVersions[nodeId] ?: materialVersion
}

/** 单个团队节点的检查点输入。 */
internal data class TeamNodeCheckpointBinding(
    val node: DelegationContract.TeamWorkflowNode,
    val effectiveAssistantId: String,
    val teamTask: String,
    val context: List<UIMessage>,
    val dependencies: Map<String, DelegationContract.DelegationResult?>,
    val materialVersion: String,
    val authorizationScope: String,
    val origin: DelegationOrigin?,
    val callerAssistantId: String?,
)

/**
 * 团队工作流节点的检查点键。
 *
 * 键绑定节点的完整输入：节点身份与分工、实际执行成员、共享上下文摘要、
 * 每个前置结果的完整 SHA-256 摘要、材料版本与授权作用域。不把前置结果
 * 截断后的文本当作身份，因此前置结果任意位置变化都只使依赖它的节点失效，
 * 无关分支仍可复用。
 */
internal object TeamWorkflowCheckpoint {
    const val VERSION = "team-node-v2"

    fun key(binding: TeamNodeCheckpointBinding): String = Hashing.sha256Hex(canonical(binding)).take(32)

    /**
     * 旧版本写入的检查点键：只绑定截断后的可见任务与节点身份。
     * 仅用于读取旧日志，新记录一律使用 [key]。
     */
    fun legacyKey(journal: WorkflowJournal, node: DelegationContract.TeamWorkflowNode, visibleTask: String): String =
        journal.computeKey(visibleTask, "${node.id}|${node.assistantId}|${node.taskTemplate}")

    private fun canonical(binding: TeamNodeCheckpointBinding): String = buildString {
        val node = binding.node
        append("version=").append(VERSION).append('\n')
        append("node=").append(node.id).append('\n')
        append("assistant=").append(binding.effectiveAssistantId).append('\n')
        append("template=").append(Hashing.sha256Hex(node.taskTemplate)).append('\n')
        append("mode=").append(node.mode.name).append('\n')
        append("depends=").append(node.dependsOn.joinToString(",")).append('\n')
        append("task=").append(Hashing.sha256Hex(binding.teamTask)).append('\n')
        binding.context.forEachIndexed { index, message ->
            append("context").append(index).append('=')
                .append(message.role.name).append(':')
                .append(Hashing.sha256Hex(message.content)).append('\n')
        }
        node.dependsOn.forEach { dependencyId ->
            val dependency = binding.dependencies[dependencyId]
            append("dependency=").append(dependencyId).append(':')
            if (dependency == null) {
                append("missing")
            } else {
                append(dependency.success).append(':')
                    .append(Hashing.sha256Hex(dependency.resultText)).append(':')
                    .append(Hashing.sha256Hex(dependency.error.orEmpty()))
            }
            append('\n')
        }
        append("material=").append(binding.materialVersion).append('\n')
        append("authorization=").append(binding.authorizationScope).append('\n')
        val origin = binding.origin
        if (origin == null) {
            append("origin=none\n")
        } else {
            append("origin=").append(origin.surface.name).append(':')
                .append(origin.sessionId).append(':')
                .append(origin.assistantId.orEmpty()).append(':')
                .append(origin.turnId).append(':')
                .append(origin.anchorMessageId).append(':')
                .append(origin.branchId).append('\n')
        }
        append("caller=").append(binding.callerAssistantId.orEmpty()).append('\n')
    }
}
