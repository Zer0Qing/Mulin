package io.zer0.muse.data.agentbot

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

private const val LIVE_ORIGIN_JOIN =
    " JOIN bot_tasks t ON t.taskId = s.taskId " +
        "JOIN sessions chat ON chat.id = s.originSessionId " +
        "JOIN messages anchor ON anchor.id = s.requestMessageId AND anchor.sessionId = chat.id " +
        "JOIN bot_live_inputs source ON source.messageId = anchor.id AND source.botId = s.botId " +
        "AND source.originSessionId = chat.id AND source.spaceId = s.spaceId AND source.generation = s.generation " +
        "JOIN bot_bindings bot ON bot.botId = s.botId AND bot.assistantId = chat.assistantId " +
        "JOIN assistants assistant ON assistant.id = chat.assistantId "

private const val LIVE_ORIGIN =
    " t.botId = s.botId AND t.originSessionId = s.originSessionId AND t.requestMessageId = s.requestMessageId " +
        "AND t.native_live = 1 AND t.revision = s.revision AND t.scoped_skill_space_id = ('space:' || s.spaceId) " +
        "AND chat.deletedAt IS NULL AND chat.archived = 0 AND chat.isAgentSession = 1 AND chat.isMiniPhone = 0 " +
        "AND chat.external_a2a_session = 0 AND bot.enabled = 1 AND assistant.enabled = 1 " +
        "AND anchor.deletedAt IS NULL AND anchor.role = 'USER' " +
        "AND source.messageSequence = CASE WHEN anchor.commitSeq > 0 THEN anchor.commitSeq ELSE anchor.seq END " +
        "AND NOT EXISTS(SELECT 1 FROM bot_routine_workflow_runs workflow WHERE workflow.runId = chat.id " +
        "AND workflow.originSessionId = chat.id)"

private const val LIVE_SCOPE =
    " AND s.botId = :botId AND s.originSessionId = :sessionId AND s.spaceId = :spaceId AND s.generation = :generation "

@Dao
internal interface BotLiveLedgerDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertReceipt(receipt: BotLiveReceipt): Long

    @Update
    suspend fun updateReceipt(receipt: BotLiveReceipt)

    @Query("SELECT * FROM bot_live_receipts WHERE receiptId = :id")
    suspend fun receipt(id: String): BotLiveReceipt?

    @Query("UPDATE bot_live_receipts SET stage = 'DISMISSED' WHERE receiptId = :id AND stage <> 'DELIVERED'")
    suspend fun retireWakeReceipt(id: String)

    @Query(
        "SELECT * FROM bot_live_receipts WHERE taskId = :taskId AND source = 'TERMINAL' " +
            "ORDER BY registeredAt DESC LIMIT 1",
    )
    suspend fun terminalReceipt(taskId: String): BotLiveReceipt?

    @Query(
        "SELECT * FROM bot_live_receipts WHERE generation = :generation AND source = 'TERMINAL' " +
            "AND stage IN ('PREPARED', 'WAITING', 'READY', 'CLAIMED', 'CONSUMED', 'REVIEW') " +
            "AND deliveredAt IS NULL ORDER BY registeredAt",
    )
    suspend fun pendingReceipts(generation: Long): List<BotLiveReceipt>

    @Query(
        "SELECT * FROM bot_live_receipts WHERE taskId = :taskId AND runId = :runId " +
            "AND source = 'FILE' AND stage = 'OBSERVED' AND fact = 'FILE_VERIFIED'",
    )
    suspend fun verifiedFilesForWake(taskId: String, runId: String): List<BotLiveReceipt>

    @Query("SELECT receiptId FROM bot_live_receipts WHERE botId = :botId AND originSessionId = :sessionId AND deliveredAt IS NOT NULL")
    suspend fun deliveredReceiptMessageIds(botId: String, sessionId: String): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertInput(input: BotLiveInput): Long

    @Query("SELECT * FROM bot_live_inputs WHERE messageId = :messageId")
    suspend fun input(messageId: String): BotLiveInput?

    @Insert
    suspend fun insertState(state: BotLiveState)

    @Update
    suspend fun updateState(state: BotLiveState)

    @Query("SELECT * FROM bot_live_tasks WHERE taskId = :taskId")
    suspend fun state(taskId: String): BotLiveState?

    @Query("SELECT * FROM bot_live_tasks WHERE requestMessageId = :messageId")
    suspend fun stateForInput(messageId: String): BotLiveState?

    @Query("SELECT * FROM bot_live_tasks WHERE processId <> :processId AND generation = :generation ORDER BY taskId")
    suspend fun interrupted(processId: String, generation: Long): List<BotLiveState>

    @Query("UPDATE bot_live_tasks SET generation = -1, revoked = 1")
    suspend fun quarantineRestoredStates()

    @Query(
        "SELECT s.* FROM bot_live_tasks s" + LIVE_ORIGIN_JOIN +
            "WHERE" + LIVE_ORIGIN + LIVE_SCOPE + "ORDER BY s.updatedAt DESC, s.taskId",
    )
    fun observeStates(botId: String, sessionId: String, spaceId: String, generation: Long): Flow<List<BotLiveState>>

    @Query(
        "SELECT s.* FROM bot_live_tasks s" + LIVE_ORIGIN_JOIN +
            "WHERE" + LIVE_ORIGIN + LIVE_SCOPE + "ORDER BY s.updatedAt DESC, s.taskId",
    )
    suspend fun listStates(botId: String, sessionId: String, spaceId: String, generation: Long): List<BotLiveState>

    @Query(
        "SELECT s.* FROM bot_live_tasks s" + LIVE_ORIGIN_JOIN + "WHERE" + LIVE_ORIGIN +
            "AND s.spaceId = :spaceId AND s.generation = :generation AND s.processId = :processId " +
            "AND s.controlSequence > s.appliedSequence AND s.phase NOT IN ('CANCELLED', 'FINISHED') " +
            "AND t.status NOT IN ('SUCCEEDED', 'PARTIAL', 'FAILED', 'CANCELLED', 'UNKNOWN') " +
            "ORDER BY s.updatedAt, s.taskId",
    )
    suspend fun pendingControlStates(spaceId: String, generation: Long, processId: String): List<BotLiveState>

    @Insert
    suspend fun insertCommand(command: BotLiveCommand)

    @Update
    suspend fun updateCommand(command: BotLiveCommand)

    @Query("SELECT * FROM bot_live_commands WHERE taskId = :taskId AND sourceId = :sourceId")
    suspend fun commandBySource(taskId: String, sourceId: String): BotLiveCommand?

    @Query("SELECT EXISTS(SELECT 1 FROM bot_live_commands WHERE sourceId = :sourceId AND kind <> 'FREEZE')")
    suspend fun sourceUsedForControl(sourceId: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM bot_live_commands WHERE sourceId = :sourceId)")
    suspend fun sourceHasCommand(sourceId: String): Boolean

    @Query("SELECT * FROM bot_live_commands WHERE taskId = :taskId AND sequence = :sequence")
    suspend fun command(taskId: String, sequence: Long): BotLiveCommand?

    @Query("SELECT * FROM bot_live_commands WHERE taskId = :taskId AND kind = 'AMEND' AND status = 'APPLIED' ORDER BY sequence")
    suspend fun appliedAmendments(taskId: String): List<BotLiveCommand>

    @Query("UPDATE bot_live_commands SET status = 'RECEIVED', claimToken = NULL WHERE taskId = :taskId AND status = 'CLAIMED'")
    suspend fun resetCommandClaims(taskId: String)

    @Query(
        "UPDATE bot_live_commands SET status = 'SUPERSEDED', claimToken = NULL, settledAt = :now " +
            "WHERE taskId = :taskId AND sequence < :sequence AND status IN ('RECEIVED', 'CLAIMED')",
    )
    suspend fun supersedeCommands(taskId: String, sequence: Long, now: Long)

    @Insert
    suspend fun insertAction(receipt: BotLiveActionReceipt)

    @Update
    suspend fun updateAction(receipt: BotLiveActionReceipt)

    @Query("SELECT * FROM bot_live_actions WHERE taskId = :taskId AND actionId = :actionId")
    suspend fun action(taskId: String, actionId: String): BotLiveActionReceipt?

    @Query("SELECT * FROM bot_live_actions WHERE taskId = :taskId AND kind = :kind AND actionDigest = :digest")
    suspend fun actionForDigest(taskId: String, kind: BotLiveActionKind, digest: String): BotLiveActionReceipt?

    @Query("SELECT * FROM bot_live_actions WHERE approvalId = :approvalId")
    suspend fun actionForApproval(approvalId: String): BotLiveActionReceipt?

    @Query(
        "SELECT * FROM bot_live_actions WHERE taskId = :taskId AND status IN ('SENT', 'UNKNOWN') ORDER BY updatedAt, actionId",
    )
    suspend fun unresolvedActions(taskId: String): List<BotLiveActionReceipt>

    @Query(
        "UPDATE bot_live_actions SET status = 'INVALIDATED', updatedAt = :now " +
            "WHERE taskId = :taskId AND status IN ('PREPARED', 'APPROVED')",
    )
    suspend fun invalidateUnsent(taskId: String, now: Long)

    @Query("UPDATE bot_live_actions SET status = 'UNKNOWN', updatedAt = :now WHERE taskId = :taskId AND status = 'SENT'")
    suspend fun markInterruptedActions(taskId: String, now: Long)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertProgress(event: BotLiveProgressEvent): Long

    @Query("SELECT * FROM bot_live_progress WHERE eventId = :eventId")
    suspend fun progress(eventId: String): BotLiveProgressEvent?

    @Query(
        "SELECT p.* FROM bot_live_progress p JOIN bot_live_tasks s ON s.taskId = p.taskId" + LIVE_ORIGIN_JOIN +
            "WHERE" + LIVE_ORIGIN + LIVE_SCOPE + "AND s.processId = :processId AND p.generation = :generation " +
            "AND p.deliveredAt IS NULL AND p.superseded = 0 " +
            "ORDER BY p.taskId, p.sequence",
    )
    fun observePendingProgress(
        botId: String,
        sessionId: String,
        spaceId: String,
        generation: Long,
        processId: String,
    ): Flow<List<BotLiveProgressEvent>>

    @Query(
        "SELECT * FROM bot_live_progress WHERE taskId = :taskId AND deliveredAt IS NULL AND superseded = 0 " +
            "ORDER BY sequence LIMIT 1",
    )
    suspend fun nextProgress(taskId: String): BotLiveProgressEvent?

    @Query("SELECT * FROM bot_live_progress WHERE taskId = :taskId AND superseded = 0 ORDER BY sequence DESC LIMIT 1")
    suspend fun latestProgress(taskId: String): BotLiveProgressEvent?

    @Query(
        "SELECT p.eventId FROM bot_live_progress p JOIN bot_live_tasks s ON s.taskId = p.taskId " +
            "WHERE s.botId = :botId AND s.originSessionId = :sessionId AND p.deliveredAt IS NOT NULL",
    )
    suspend fun deliveredProgressMessageIds(botId: String, sessionId: String): List<String>

    @Query("UPDATE bot_live_progress SET superseded = 1 WHERE taskId = :taskId AND deliveredAt IS NULL")
    suspend fun supersedePendingProgress(taskId: String)

    @Query(
        "UPDATE bot_live_progress SET superseded = 1 WHERE taskId = :taskId AND deliveredAt IS NULL " +
            "AND kind IN ('ACCEPTED', 'MILESTONE', 'CHECKPOINT')",
    )
    suspend fun supersedeOrdinaryProgress(taskId: String)

    @Query("UPDATE bot_live_progress SET deliveredAt = :now WHERE eventId = :eventId AND deliveredAt IS NULL AND superseded = 0")
    suspend fun markProgressDelivered(eventId: String, now: Long): Int
}
