package io.zer0.muse.ui.agentbot

enum class AgentPresenceState {
    IDLE,
    WORKING,
    NEEDS_ATTENTION,
}

internal fun deriveAgentPresenceState(
    pendingApprovalCount: Int,
    isStreaming: Boolean,
    activeTaskCount: Int,
): AgentPresenceState = when {
    pendingApprovalCount > 0 -> AgentPresenceState.NEEDS_ATTENTION
    isStreaming || activeTaskCount > 0 -> AgentPresenceState.WORKING
    else -> AgentPresenceState.IDLE
}
