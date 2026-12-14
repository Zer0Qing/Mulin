package io.zer0.muse.ui.agentbot

enum class WatcherCardAction { CHECK, PAUSE, RESUME, END, RETRY_STOP }

data class AgentWatcherFeedback(
    val actions: Map<String, ActionState> = emptyMap(),
    val ended: EndedReceipt? = null,
) {
    data class ActionState(val action: WatcherCardAction, val result: Result? = null)
    data class EndedReceipt(val watcherId: String, val title: String)

    enum class Result {
        BASELINE_SAVED,
        UNCHANGED,
        CHANGED,
        CLOUD_SYNCED,
        REMINDER_SENT,
        REMINDER_PENDING,
        PAUSED,
        RESUMED,
        ENDED,
        REMOTE_STOPPED,
        REMOTE_PENDING,
        UNAVAILABLE,
        FAILED,
    }
}
