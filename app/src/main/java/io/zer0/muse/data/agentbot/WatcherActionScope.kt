package io.zer0.muse.data.agentbot

import io.zer0.common.ProcessWriteGate

internal data class WatcherActionScope(
    val botId: String,
    val sessionId: String,
    val restoreGeneration: Long,
    val createdAt: Long,
) {
    fun matches(watcher: AgentWatcherEntity): Boolean =
        !ProcessWriteGate.restoring && ProcessWriteGate.generation == restoreGeneration &&
            (watcher.botId.isBlank() || watcher.botId == botId) &&
            watcher.originSessionId == sessionId && watcher.createdAt == createdAt
}

internal enum class WatcherChangeOutcome { SAVED, REMOTE_PENDING, UNAVAILABLE }

internal val AgentWatcherEntity.isWaitingForRemoteStop: Boolean
    get() = (status == AgentWatcherStatus.PAUSED || status == AgentWatcherStatus.ENDED) && remoteWatcherId.isNotBlank()
