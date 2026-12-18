package io.zer0.muse.ui.agentbot

data class AgentReconnectFeedback(
    val cards: Map<String, CardState> = emptyMap(),
    val receipt: Receipt? = null,
) {
    enum class CardState(val pending: Boolean = false) {
        CHECKING(true),
        QUEUING(true),
        DISMISSING(true),
        NODE_OFFLINE,
        NODE_UNAVAILABLE,
        TASK_UNAVAILABLE,
        CHANGED,
        RETRY_FAILED,
        DISMISS_FAILED,
    }

    sealed interface Receipt {
        data class TaskQueued(val taskId: String) : Receipt
        data object NodeOnline : Receipt
    }
}
