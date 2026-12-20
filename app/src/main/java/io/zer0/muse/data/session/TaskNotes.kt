package io.zer0.muse.data.session

import androidx.room.withTransaction
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.data.agentbot.BotEventKind
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

data class TaskReceiptRow(val question: String, val receipt: String?, val revision: Long)

internal class TaskNotes(private val db: MuseDb) {
    fun observe(session: String, assistant: String, space: String, bot: Boolean, generation: Long) =
        db.messageDao().observeTaskReceipts(session, assistant, bot).distinctUntilChanged().map { rows ->
            if (!current(generation)) return@map emptyMap()
            rows.mapNotNull { row ->
                val owner = TaskOrigin(session, assistant, space, row.question, row.revision)
                TaskFollowUp.read(row.receipt, owner)?.let { row.question to it }
            }.toMap()
        }.catch {
            Logger.w("TaskNotes", "Could not read task status")
            emit(emptyMap())
        }

    private fun current(generation: Long) = !ProcessWriteGate.restoring && generation == ProcessWriteGate.generation

    private suspend fun owns(owner: TaskOrigin): Boolean {
        val session = db.sessionDao().getById(owner.session) ?: return false
        if (session.deletedAt != null || session.archived || session.externalA2aSession || session.isMiniPhone ||
            session.assistantId != owner.assistant
        ) return false
        if (owner.revision == 0L) return true
        val binding = db.botBindingDao().getById(owner.assistant) ?: return false
        val events = db.botEventDao()
        val event = events.findByDedupeKey("input:" + owner.question) ?: return false
        return session.isAgentSession && binding.enabled && binding.assistantId == owner.assistant &&
            binding.canonicalAgentSessionId == owner.session && event.kind == BotEventKind.USER_INPUT_RECEIVED &&
            event.botId == owner.assistant && event.originSessionId == owner.session && event.sequence == owner.revision &&
            events.latestUserInputSequence(owner.assistant, owner.session) == owner.revision
    }

    suspend fun change(
        owner: TaskOrigin,
        generation: Long,
        checkpointId: String? = null,
        currentTurn: () -> Boolean,
        update: (TaskFollowUp) -> TaskFollowUp?,
    ): Boolean {
        fun valid() = current(generation) && currentTurn()
        if (!owner.valid() || !valid()) return false
        return resultOf {
            db.withTransaction {
                if (!valid() || !owns(owner)) return@withTransaction false
                val messages = db.messageDao()
                val question = messages.getById(owner.session, owner.question) ?: return@withTransaction false
                if (question.role != "USER" || question.deletedAt != null || question.superseded) return@withTransaction false
                val previous = question.reasoningReceiptJson
                val note = TaskFollowUp.read(previous, owner)
                if (note == null && previous?.contains(TaskFollowUp.KEY) == true) return@withTransaction false
                val next = update(note ?: TaskFollowUp(owner)) ?: return@withTransaction false
                val encoded = next.encode(previous)
                if (next.owner != owner || !valid()) return@withTransaction false
                if (previous != encoded && messages.updateTaskReceipt(owner.session, owner.question, previous, encoded) != 1) {
                    return@withTransaction false
                }
                if (checkpointId != null) {
                    val checkpoints = db.generationCheckpointDao()
                    checkpoints.getByAssistantMessageId(checkpointId)?.let { draft ->
                        check(draft.sessionId == owner.session && draft.userMessageId == owner.question)
                        checkpoints.deleteByAssistantMessageId(checkpointId)
                    }
                }
                check(valid())
                true
            }
        }.onError { _, _ -> Logger.w("TaskNotes", "Could not save task status") }.getOrNull() == true
    }
}
