package io.zer0.muse.data.agentbot

import androidx.room.withTransaction
import io.zer0.ai.core.MessageRole
import io.zer0.muse.data.session.MuseDb

internal suspend fun BotLiveLedger.readActionSources(permit: BotLivePermit): List<BotLiveActionSource>? {
    if (this !== BotLiveEnvironment.repository.liveLedger) return null
    val binding = permit.binding
    val db = MuseDb.get(BotLiveEnvironment.app)
    val dao = db.botLiveLedgerDao()
    return db.withTransaction {
        if (!canExecute(permit)) return@withTransaction null
        val state = dao.state(binding.taskId) ?: return@withTransaction null
        if (state.processId != claimProcessId || state.binding != binding || state.stateVersion != permit.stateVersion ||
            state.appliedSequence != permit.controlSequence
        ) {
            return@withTransaction null
        }

        suspend fun read(messageId: String, expectedRevision: Long): BotLiveActionSource? {
            val input = dao.input(messageId) ?: return null
            if (input.botId != binding.botId || input.originSessionId != binding.originSessionId ||
                input.spaceId != binding.spaceId || input.generation != binding.generation || input.requestRevision != expectedRevision
            ) {
                return null
            }
            val message = db.messageDao().getById(binding.originSessionId, messageId) ?: return null
            val sequence = message.commitSeq.takeIf { it > 0L } ?: message.seq
            if (message.role != MessageRole.USER.name || message.deletedAt != null || sequence != input.messageSequence) return null
            return BotLiveActionSource(message.content, message.createdAt)
        }

        val original = read(binding.requestMessageId, state.requestRevision) ?: return@withTransaction null
        val controls = dao.readActionControls(binding.taskId, state.appliedSequence, ::read) ?: return@withTransaction null
        (listOf(original) + controls).takeIf { canExecute(permit) }
    }
}

internal suspend fun BotLiveLedgerDao.readActionControls(
    taskId: String,
    appliedSequence: Long,
    read: suspend (messageId: String, requestRevision: Long) -> BotLiveActionSource?,
): List<BotLiveActionSource>? {
    val sources = mutableListOf<BotLiveActionSource>()
    for (sequence in 1L..appliedSequence) {
        val command = command(taskId, sequence) ?: return null
        if (command.kind != BotLiveCommandKind.AMEND && command.kind != BotLiveCommandKind.PAUSE) continue
        val activeScope = when (command.status) {
            BotLiveCommandStatus.APPLIED -> true
            BotLiveCommandStatus.SUPERSEDED -> false
            BotLiveCommandStatus.RECEIVED, BotLiveCommandStatus.CLAIMED,
            BotLiveCommandStatus.NEEDS_CONFIRMATION, BotLiveCommandStatus.NOT_EXECUTED,
            -> continue
        }
        val messageId = command.sourceMessageId ?: continue
        val revision = command.inputRevision ?: return null
        val source = read(messageId, revision) ?: return null
        // A new region or period cannot release an earlier restriction in the same message.
        sources += source.copy(activeScope = activeScope)
    }
    return sources
}
