package io.zer0.muse.data.agentbot

internal data class TeamMemberRetrySource(
    val taskId: String,
    val requestId: String,
    val botId: String,
    val sessionId: String,
    val restoreGeneration: Long,
)

internal data class TeamMemberRetryRoute(
    val source: TeamMemberRetrySource,
    val nodeId: String,
    val taskId: String,
)

internal sealed interface TeamMemberRetryStatus {
    data class Available(val nodeIds: Set<String>) : TeamMemberRetryStatus
    data class Recorded(val route: TeamMemberRetryRoute, val progress: TeamMemberRetryProgress) : TeamMemberRetryStatus
    data object Unavailable : TeamMemberRetryStatus
}

internal enum class TeamMemberRetryProgress { ACCEPTED, PROCESSING, UNCONFIRMED, COMPLETED, FAILED }
