package io.zer0.muse.data.agentbot

import io.zer0.common.ProcessWriteGate
import io.zer0.muse.computenode.MuseNodeError
import io.zer0.muse.computenode.MuseNodeException
import io.zer0.muse.data.computenode.ComputeNodeStatus

internal class AgentReconnectService(
    private val repository: AgentBotRepository,
    private val refreshNode: suspend (String) -> ComputeNodeStatus?,
) {
    sealed interface Outcome {
        data class TaskQueued(val taskId: String) : Outcome
        data object NodeOnline : Outcome
        data object NodeOffline : Outcome
        data object NodeUnavailable : Outcome
        data object TaskUnavailable : Outcome
        data object Changed : Outcome
        data object Dismissed : Outcome
    }

    suspend fun dismiss(card: BotMessageCardEntity, generation: Long): Outcome =
        if (repository.finishReconnectCard(card, generation, connected = false)) Outcome.Dismissed else Outcome.Changed

    suspend fun recover(card: BotMessageCardEntity, generation: Long, isCurrent: () -> Boolean): Outcome {
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation ||
            card.status != BotCardStatus.ACTIVE || repository.getMessageCard(card.cardId) != card || !isCurrent()
        ) {
            return Outcome.Changed
        }
        return when (card.reconnectTarget()) {
            ReconnectTarget.TASK -> repository.retryTaskFromReconnect(card, generation)
                ?.let { Outcome.TaskQueued(it.taskId) } ?: Outcome.TaskUnavailable
            ReconnectTarget.COMPUTE_NODE -> verifyNode(card, generation, isCurrent)
            null -> Outcome.Changed
        }
    }

    private suspend fun verifyNode(
        card: BotMessageCardEntity,
        generation: Long,
        isCurrent: () -> Boolean,
    ): Outcome {
        val status = try {
            refreshNode(card.taskId)
        } catch (e: MuseNodeException) {
            if (e.error != MuseNodeError.NODE_NOT_CONFIGURED) throw e
            return Outcome.NodeUnavailable
        }
        if (!isCurrent()) return Outcome.Changed
        return when (status) {
            ComputeNodeStatus.ONLINE -> {
                val resolved = repository.finishReconnectCard(card, generation, connected = true)
                // A health event can finish the same notice while the manual check is in flight.
                val alreadyResolved = !resolved && repository.getMessageCard(card.cardId)?.let {
                    it.status == BotCardStatus.RESOLVED && it.selectedOptionId == "online" &&
                        it.botId == card.botId && it.originSessionId == card.originSessionId &&
                        it.createdAt == card.createdAt
                } == true
                if (resolved || alreadyResolved) Outcome.NodeOnline else Outcome.Changed
            }
            ComputeNodeStatus.OFFLINE, ComputeNodeStatus.ERROR -> Outcome.NodeOffline
            ComputeNodeStatus.UNINITIALIZED, ComputeNodeStatus.BOOTSTRAPPING, null -> Outcome.NodeUnavailable
        }
    }
}
