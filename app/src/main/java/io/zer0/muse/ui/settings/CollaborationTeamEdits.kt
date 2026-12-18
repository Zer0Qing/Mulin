package io.zer0.muse.ui.settings

import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.data.AgentTeam
import io.zer0.muse.data.MultiAgentConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.tools.DelegationContract.TeamWorkflow

internal fun applyCollaborationTeamEdit(config: MultiAgentConfig, original: AgentTeam, updated: AgentTeam): MultiAgentConfig? {
    if (updated.workflow?.let { !it.hasAssignedAssistants() || !it.hasResolvableDependencies() } == true) return null
    if (original.id.isBlank()) {
        if (config.teams.any { it.id == updated.id }) return null
        return config.copy(teams = config.teams + updated)
    }
    if (original !in config.teams) return null
    return config.copy(teams = config.teams.map { if (it.id == original.id) updated else it })
}

internal suspend fun SettingsRepository.applyTeamChange(change: (MultiAgentConfig) -> MultiAgentConfig?): Boolean {
    var applied = false
    val saved = resultOf {
        updateMultiAgentConfig { current ->
            val next = change(current)
            applied = next != null
            next ?: current
        }
    }.onError { _, cause -> Logger.w("MultiAgentSettings", "Could not save the team change", cause) }
    return saved.isSuccess && applied
}

internal fun TeamWorkflow.withoutCollaborationNode(nodeId: String): TeamWorkflow = copy(
    nodes = nodes.filterNot { it.id == nodeId }.map { node -> node.copy(dependsOn = node.dependsOn - nodeId) },
)

internal fun TeamWorkflow.hasAssignedAssistants(): Boolean = nodes.all { it.assistantId.isNotBlank() }

internal fun TeamWorkflow.hasResolvableDependencies(): Boolean {
    val pending = nodes.associate { it.id to it.dependsOn }.toMutableMap()
    if (pending.size != nodes.size || "" in pending) return false
    val nodeIds = pending.keys.toSet()
    while (pending.isNotEmpty()) {
        val ready = pending.filterValues { dependencies -> dependencies.all { it in nodeIds && it !in pending } }.keys
        if (ready.isEmpty()) return false
        pending.keys.removeAll(ready)
    }
    return true
}
