package io.zer0.muse.tools

import io.zer0.muse.data.AgentTeam
import io.zer0.muse.data.MultiAgentConfig
import io.zer0.muse.tools.DelegationContract.DelegationRequest.TargetType
import kotlinx.serialization.Serializable

/** The identity and definition selected by the user, independently of the goal text. */
@Serializable
internal data class ExplicitDelegationTarget(
    val type: TargetType,
    val id: String,
    val label: String,
    val teamRevision: String? = null,
) {
    fun matches(config: MultiAgentConfig): Boolean = config.enabled && when (type) {
        TargetType.ASSISTANT -> id.isNotBlank() && teamRevision == null
        TargetType.TEAM -> teamRevision != null && config.teams.any { team ->
            team.id == id && teamWorkflowRevision(team, config.llmReviewEnabled) == teamRevision &&
                team.executionMemberIds().isNotEmpty()
        }
    }

    companion object {
        fun team(team: AgentTeam, config: MultiAgentConfig, label: String) = ExplicitDelegationTarget(
            type = TargetType.TEAM,
            id = team.id,
            label = label,
            teamRevision = teamWorkflowRevision(team, config.llmReviewEnabled),
        )
    }
}

internal fun AgentTeam.executionMemberIds(): List<String> =
    workflow?.nodes?.takeIf { it.isNotEmpty() }?.map { it.assistantId } ?: memberIds

@Serializable
internal data class ExplicitDelegation(
    val target: ExplicitDelegationTarget,
    val goal: String,
    val originSpaceId: String,
    val originBotId: String,
    val quotedMessageId: String? = null,
    val quotedText: String? = null,
)

@Serializable
internal data class ExplicitDelegationOrigin(
    val botId: String,
    val sessionId: String,
    val turnId: String,
    val branchId: String,
    val messageId: String,
    val spaceId: String,
)

@Serializable
internal data class AcceptedExplicitDelegation(
    val target: ExplicitDelegationTarget,
    val origin: ExplicitDelegationOrigin,
    val quotedMessageId: String? = null,
    val quotedText: String? = null,
    val retrySelection: TeamRetrySelection? = null,
)
