package io.zer0.muse.data.agentbot

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

// 只有本地 Agent 会话的所有者能通过原始用户消息看到其他执行者的任务。
private const val BOARD_TASK = "t.originSessionId = :sessionId AND (t.botId = :botId OR EXISTS (" +
    "SELECT 1 FROM sessions owner JOIN messages anchor ON anchor.sessionId = owner.id " +
    "WHERE owner.id = t.originSessionId AND owner.assistantId = :botId AND owner.isAgentSession = 1 " +
    "AND owner.deletedAt IS NULL AND owner.external_a2a_session = 0 AND anchor.id = t.requestMessageId " +
    "AND anchor.deletedAt IS NULL AND anchor.superseded = 0 AND anchor.role = 'USER'))"

/**
 * 任务账本的读写口。
 *
 * 只做"存取"，不做状态判断 —— 转移规则全在 [BotTaskStatusMachine]，
 * 那里能用穷尽 when 把非法转移变成编译期错误。DAO 里散落 if 判断，
 * 迟早会出现两个入口各自允许一半的状态。
 */
@Dao
interface BotTaskDao {

    @Upsert
    suspend fun upsert(task: BotTaskEntity)

    /** 备份恢复的批量入口。 */
    @Upsert
    suspend fun upsertAll(tasks: List<BotTaskEntity>)

    @Query("SELECT * FROM bot_tasks WHERE taskId = :taskId LIMIT 1")
    suspend fun getById(taskId: String): BotTaskEntity?

    @Query("SELECT * FROM bot_tasks WHERE taskId = :taskId LIMIT 1")
    fun observeById(taskId: String): Flow<BotTaskEntity?>

    @Query("SELECT * FROM bot_tasks WHERE botId = :botId ORDER BY updatedAt DESC")
    suspend fun listByBot(botId: String): List<BotTaskEntity>

    @Query("SELECT * FROM bot_tasks WHERE originSessionId = :sessionId")
    suspend fun listByOriginSession(sessionId: String): List<BotTaskEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM bot_tasks WHERE originSessionId = :sessionId AND requestMessageId = :requestId)")
    suspend fun hasTaskForRequest(sessionId: String, requestId: String): Boolean

    @Query(
        "SELECT * FROM bot_tasks WHERE originSessionId = :sessionId AND (botId = :botId OR :includeDelegated = 1) " +
            "ORDER BY updatedAt DESC, taskId LIMIT :limit",
    )
    suspend fun listRecentConversationTasks(sessionId: String, botId: String, includeDelegated: Boolean, limit: Int): List<BotTaskEntity>

    @Query(
        "SELECT * FROM bot_tasks WHERE botId IN " +
            "(SELECT botId FROM bot_bindings WHERE assistantId = :assistantId)",
    )
    suspend fun listByAssistant(assistantId: String): List<BotTaskEntity>

    @Query("SELECT * FROM bot_tasks WHERE status = 'REVIEWING' ORDER BY updatedAt ASC")
    suspend fun listReviewing(): List<BotTaskEntity>

    @Query("SELECT * FROM bot_tasks WHERE status = 'RUNNING'")
    suspend fun listRunningTasks(): List<BotTaskEntity>

    @Query(
        "SELECT t.* FROM bot_tasks t WHERE t.native_live = 0 AND t.status = 'WAITING_APPROVAL' " +
            "AND (t.scoped_skill_space_id = :storedSpace OR substr(t.scoped_skill_space_id, 1, 6) != 'space:') " +
            "AND EXISTS (SELECT 1 FROM bot_approvals a WHERE a.taskId = t.taskId " +
            "AND a.native_live_state_version IS NULL AND a.status IN ('APPROVED','DENIED','EXPIRED','INVALIDATED','CANCELLED')) " +
            "ORDER BY t.taskId",
    )
    suspend fun listLegacyWaitingForSettledApproval(storedSpace: String): List<BotTaskEntity>

    @Query("SELECT * FROM bot_tasks WHERE status = 'CANCEL_REQUESTED'")
    suspend fun listCancellingTasks(): List<BotTaskEntity>

    /**
     * 页面投影用：只观察当前 assistant 与 canonical 会话的任务。
     *
     * 与 [listByBot] 分开是刻意的：调度器按 Bot 领任务（跨会话），
     * 页面只看当前会话；两者混用会让别的会话的任务出现在看板上。
     */
    @Query("SELECT * FROM bot_tasks WHERE botId = :botId AND originSessionId = :sessionId ORDER BY updatedAt DESC")
    fun observeByScope(botId: String, sessionId: String): Flow<List<BotTaskEntity>>

    @Query(
        "SELECT * FROM bot_tasks WHERE botId = :botId AND originSessionId = :sessionId " +
            "AND (taskId GLOB 'bot-goal-single:*' OR taskId GLOB 'explicit-delegation:bot-goal:*') " +
            "ORDER BY updatedAt DESC, taskId",
    )
    suspend fun listGoalPlanTasks(botId: String, sessionId: String): List<BotTaskEntity>

    @Query("SELECT t.* FROM bot_tasks t WHERE " + BOARD_TASK + " ORDER BY t.updatedAt DESC")
    fun observeBoard(botId: String, sessionId: String): Flow<List<BotTaskEntity>>

    @Query(
        "SELECT * FROM bot_tasks WHERE botId = :botId AND originSessionId = :sessionId " +
            "AND substr(requestMessageId, 1, length(:routinePrefix)) = :routinePrefix " +
            "ORDER BY createdAt DESC, taskId DESC LIMIT 20",
    )
    fun observeRoutineRuns(botId: String, sessionId: String, routinePrefix: String): Flow<List<BotTaskEntity>>

    @Query(
        "SELECT * FROM bot_tasks WHERE botId = :botId AND originSessionId = :sessionId AND status = 'SUCCEEDED' " +
            "AND substr(requestMessageId, 1, length(:prefix)) = :prefix ORDER BY createdAt, taskId",
    )
    suspend fun listSucceededRoutineWorkflowSteps(botId: String, sessionId: String, prefix: String): List<BotTaskEntity>

    @Query("SELECT * FROM bot_tasks WHERE botId = :botId AND status IN (:statuses) ORDER BY priority DESC, createdAt ASC")
    fun observeByStatuses(botId: String, statuses: List<String>): Flow<List<BotTaskEntity>>

    /** 可被 worker 领取的任务：排队中，按优先级与创建时间。 */
    @Query("SELECT * FROM bot_tasks WHERE status = 'QUEUED' ORDER BY priority DESC, createdAt ASC LIMIT :limit")
    suspend fun claimCandidates(limit: Int): List<BotTaskEntity>

    // Counts balance the rolling share across BOTs. Priority still picks each BOT's head.
    @Query(
        """
        WITH dispatches AS (
            SELECT leaseOwner, COUNT(*) AS attempts FROM bot_task_runs
            WHERE parentRunId = '' AND startedAt > 0 AND startedAt >= :since
            GROUP BY leaseOwner
        )
        SELECT t.* FROM bot_tasks t LEFT JOIN dispatches d ON d.leaseOwner = t.botId
        WHERE (t.status = 'QUEUED' OR (t.status = 'WAITING_RESOURCE' AND NOT EXISTS (
            SELECT 1 FROM bot_task_runs latest
            WHERE latest.runId = (SELECT runId FROM bot_task_runs WHERE taskId = t.taskId ORDER BY attempt DESC LIMIT 1)
              AND latest.status = 'WAITING_RESOURCE'
        ))) AND (t.native_live = 0 OR EXISTS (
            SELECT 1 FROM bot_live_tasks live WHERE live.taskId = t.taskId AND live.processId = :liveProcessId
                AND live.generation = :liveGeneration AND live.spaceId = :liveSpaceId AND live.phase IN ('QUEUED', 'RUNNING')
                AND live.revoked = 0 AND live.appliedSequence = live.controlSequence AND live.unresolvedActions = 0
        ))
        AND ((t.taskId NOT GLOB 'bot-goal-single:*' AND t.taskId NOT GLOB 'explicit-delegation:bot-goal:*') OR
            COALESCE((SELECT payloadRef FROM bot_events e
                WHERE e.taskId = t.taskId AND e.botId = t.botId AND e.originSessionId = t.originSessionId
                  AND e.kind = 'GoalPlanControl' ORDER BY e.sequence DESC LIMIT 1
            ), 'RUNNING') = 'RUNNING')
        ORDER BY COALESCE(d.attempts, 0), t.priority DESC, t.createdAt ASC, t.taskId ASC
        LIMIT :limit
        """,
    )
    suspend fun fairClaimCandidates(
        since: Long,
        limit: Int,
        liveProcessId: String = "",
        liveGeneration: Long = 0L,
        liveSpaceId: String = "",
    ): List<BotTaskEntity>

    /**
     * 等资源的任务（按优先级）。
     *
     * 单独一条查询而不是复用 [claimCandidates]：后者只查 QUEUED，
     * 拿它过滤 WAITING_RESOURCE 永远是空 —— 那会让恢复分支变成死代码。
     */
    @Query(
        "SELECT * FROM bot_tasks WHERE status = 'WAITING_RESOURCE' " +
            "ORDER BY priority DESC, createdAt ASC LIMIT :limit",
    )
    suspend fun parkedForResource(limit: Int): List<BotTaskEntity>

    /** 备份导出用。 */
    @Query("SELECT * FROM bot_tasks")
    suspend fun getAll(): List<BotTaskEntity>

    @Query("DELETE FROM bot_tasks WHERE taskId = :taskId")
    suspend fun deleteById(taskId: String)

    @Query("DELETE FROM bot_tasks WHERE taskId IN (:taskIds)")
    suspend fun deleteByIds(taskIds: List<String>)

    @Query("DELETE FROM bot_tasks")
    suspend fun deleteAll()

    @Query(
        "SELECT COUNT(*) FROM bot_tasks WHERE status IN (" +
            "'QUEUED','RUNNING','WAITING_RESOURCE','WAITING_APPROVAL','REVIEWING','CANCEL_REQUESTED')",
    )
    suspend fun countActive(): Int
}

@Dao
interface TaskRunDao {

    @Upsert
    suspend fun upsert(run: TaskRunEntity)

    @Upsert
    suspend fun upsertAll(runs: List<TaskRunEntity>)

    @Query("SELECT * FROM bot_task_runs WHERE runId = :runId LIMIT 1")
    suspend fun getById(runId: String): TaskRunEntity?

    @Query("SELECT * FROM bot_task_runs WHERE taskId = :taskId ORDER BY attempt DESC")
    suspend fun listByTask(taskId: String): List<TaskRunEntity>

    @Query("SELECT * FROM bot_task_runs WHERE taskId = :taskId ORDER BY attempt DESC LIMIT 1")
    suspend fun latestByTask(taskId: String): TaskRunEntity?

    /** 某根任务下所有委派子运行；用于重启后还原团队节点链路。 */
    @Query("SELECT * FROM bot_task_runs WHERE parentTaskId = :parentTaskId ORDER BY startedAt ASC")
    suspend fun listByParentTask(parentTaskId: String): List<TaskRunEntity>

    @Query("SELECT * FROM bot_task_runs WHERE taskId = :taskId AND attempt = :attempt LIMIT 1")
    suspend fun getByTaskAndAttempt(taskId: String, attempt: Int): TaskRunEntity?

    @Query(
        "UPDATE bot_task_runs SET model_responses = :responses, model_reported_responses = :reportedResponses, " +
            "model_input_tokens = :inputTokens, model_output_tokens = :outputTokens " +
            "WHERE runId = :runId AND taskId = :taskId AND taskRevision = :revision AND model_responses < :responses",
    )
    suspend fun recordModelUsage(
        runId: String,
        taskId: String,
        revision: Int,
        responses: Int,
        reportedResponses: Int,
        inputTokens: Long,
        outputTokens: Long,
    ): Int

    @Query("SELECT * FROM bot_task_runs WHERE status = 'RUNNING'")
    suspend fun listRunning(): List<TaskRunEntity>

    @Query("SELECT COUNT(*) FROM bot_task_runs WHERE parentRunId = '' AND leaseOwner != '' AND startedAt > 0 AND startedAt >= :since")
    suspend fun countRecentRootRuns(since: Long): Int

    @Query("SELECT COUNT(*) FROM bot_task_runs WHERE parentRunId = '' AND leaseOwner != '' AND status = 'RUNNING'")
    suspend fun countActiveRootRuns(): Int

    /** 租约到期的 run：重启后对账用。 */
    @Query("SELECT * FROM bot_task_runs WHERE status = 'RUNNING' AND leaseUntil < :now")
    suspend fun listStale(now: Long): List<TaskRunEntity>

    @Query("SELECT * FROM bot_task_runs")
    suspend fun getAll(): List<TaskRunEntity>

    @Query("DELETE FROM bot_task_runs WHERE taskId = :taskId")
    suspend fun deleteByTask(taskId: String)

    @Query("DELETE FROM bot_task_runs WHERE taskId IN (:taskIds)")
    suspend fun deleteByTasks(taskIds: List<String>)

    @Query("DELETE FROM bot_task_runs")
    suspend fun deleteAll()
}

@Dao
interface TaskStepDao {

    @Upsert
    suspend fun upsert(step: TaskStepEntity)

    @Upsert
    suspend fun upsertAll(steps: List<TaskStepEntity>)

    @Query("SELECT * FROM bot_task_steps WHERE runId = :runId ORDER BY stepIndex ASC")
    suspend fun listByRun(runId: String): List<TaskStepEntity>

    @Query("SELECT * FROM bot_task_steps WHERE stepId = :stepId LIMIT 1")
    suspend fun getById(stepId: String): TaskStepEntity?

    /** 按作用域观察当前会话所有任务的步骤记录，用于重启后完整还原动态任务卡时间线。 */
    @Query(
        "SELECT s.*, r.taskId AS ownerTaskId FROM bot_task_steps s " +
            "INNER JOIN bot_task_runs r ON s.runId = r.runId " +
            "INNER JOIN bot_tasks t ON r.taskId = t.taskId " +
            "WHERE " + BOARD_TASK + " ORDER BY s.startedAt ASC, s.stepIndex ASC",
    )
    fun observeByScope(botId: String, sessionId: String): Flow<List<ScopedTaskStep>>

    @Query(
        "SELECT s.* FROM bot_task_steps s " +
            "INNER JOIN bot_task_runs r ON s.runId = r.runId " +
            "WHERE r.taskId = :taskId " +
            "ORDER BY r.attempt DESC, s.stepIndex ASC",
    )
    suspend fun listByTask(taskId: String): List<TaskStepEntity>

    @Query("SELECT * FROM bot_task_steps")
    suspend fun getAll(): List<TaskStepEntity>

    @Query("DELETE FROM bot_task_steps WHERE runId = :runId")
    suspend fun deleteByRun(runId: String)

    @Query("DELETE FROM bot_task_steps WHERE runId IN (:runIds)")
    suspend fun deleteByRuns(runIds: List<String>)

    @Query("DELETE FROM bot_task_steps")
    suspend fun deleteAll()
}

@Dao
interface BotEventDao {

    @Insert(onConflict = androidx.room.OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(event: BotEventEntity): Long

    @Upsert
    suspend fun upsert(event: BotEventEntity)

    @Upsert
    suspend fun upsertAll(events: List<BotEventEntity>)

    @Query("SELECT * FROM bot_events WHERE eventId = :eventId LIMIT 1")
    suspend fun getById(eventId: String): BotEventEntity?

    @Query("SELECT * FROM bot_events WHERE dedupeKey = :dedupeKey LIMIT 1")
    suspend fun findByDedupeKey(dedupeKey: String): BotEventEntity?

    @Query("SELECT * FROM bot_events WHERE kind = 'MessageHandoffRequest' AND dedupeKey GLOB :sourcePattern ORDER BY sequence DESC")
    suspend fun handoffRequests(sourcePattern: String): List<BotEventEntity>

    @Query(
        "SELECT task.* FROM bot_events AS event JOIN bot_tasks AS task ON task.taskId = event.taskId " +
            "WHERE event.kind = 'TaskAccepted' AND event.botId = :botId AND event.originSessionId = :sessionId " +
            "AND task.botId = :botId AND task.originSessionId = :sessionId " +
            "AND substr(event.dedupeKey, 1, length(:prefix)) = :prefix ORDER BY event.sequence DESC LIMIT 1",
    )
    suspend fun findLegacyRetryTask(botId: String, sessionId: String, prefix: String): BotTaskEntity?

    @Query("DELETE FROM bot_events WHERE eventId = :eventId")
    suspend fun deleteById(eventId: String)

    @Query("DELETE FROM bot_events WHERE kind = :kind AND consumedAt > 0 AND createdAt < :cutoff")
    suspend fun deleteConsumedBefore(kind: String, cutoff: Long): Int

    /**
     * 某个任务某一轮里最后一次某类事件。
     *
     * 发布前要拿它复核"审核结论仍是允许发布的那一份" —— 消费方不能只信
     * 发布事实自己带的结论，否则一条过期的发布事实会以审核名义发出去。
     */
    @Query(
        "SELECT * FROM bot_events WHERE taskId = :taskId AND runId = :runId AND kind = :kind " +
            "ORDER BY sequence DESC LIMIT 1",
    )
    suspend fun latestOfKind(taskId: String, runId: String, kind: String): BotEventEntity?

    @Query(
        "SELECT * FROM bot_events WHERE taskId = :taskId AND botId = :botId AND originSessionId = :sessionId " +
            "AND kind IN ('ReviewReady', 'TaskSteered', 'TaskSteeringReceived', 'TaskUserDecision', " +
            "'TaskDeviceReceipt', 'TaskDeviceSelection') ORDER BY sequence ASC",
    )
    suspend fun listHistoryEvents(taskId: String, botId: String, sessionId: String): List<BotEventEntity>

    @Query(
        "SELECT * FROM bot_events WHERE botId = :botId AND originSessionId = :sessionId " +
            "AND kind IN ('GoalPlanAccepted', 'GoalPlanControl', 'GoalPlanStep', 'GoalPlanDockHidden') ORDER BY sequence ASC",
    )
    suspend fun listGoalPlanEvents(botId: String, sessionId: String): List<BotEventEntity>

    @Query(
        "SELECT * FROM bot_events WHERE botId = :botId AND originSessionId = :sessionId AND taskId = :taskId " +
            "AND kind IN ('GoalPlanRelated', 'GoalPlanRelatedRemoved') ORDER BY sequence ASC",
    )
    suspend fun listGoalRelatedEvents(botId: String, sessionId: String, taskId: String): List<BotEventEntity>

    @Query(
        "SELECT * FROM bot_events WHERE taskId = :taskId AND runId = :runId " +
            "AND kind = 'GoalPlanStep' ORDER BY sequence ASC",
    )
    suspend fun goalPlanSteps(taskId: String, runId: String): List<BotEventEntity>

    /** 未消费事件，按序号升序 —— 顺序对"先接单后汇报"是语义要求。 */
    @Query("SELECT * FROM bot_events WHERE botId = :botId AND consumedAt = 0 ORDER BY sequence ASC LIMIT :limit")
    suspend fun pending(botId: String, limit: Int): List<BotEventEntity>

    @Query(
        "SELECT e.* FROM bot_events e JOIN bot_tasks t ON t.taskId = e.taskId " +
            "WHERE e.consumedAt = 0 AND e.botId = t.botId AND e.originSessionId = t.originSessionId " +
            "AND (substr(t.taskId, 1, length(:prefix)) = :prefix OR t.taskId GLOB 'bot-goal-single:*') " +
            "AND e.kind IN ('TaskPublicationReady','TaskFailed','ReviewReady','TaskResultReady') " +
            "AND NOT EXISTS (SELECT 1 FROM bot_bindings b WHERE b.botId = t.botId) " +
            "ORDER BY e.createdAt, e.sequence LIMIT :limit",
    )
    suspend fun pendingUnboundExplicitPublications(prefix: String, limit: Int): List<BotEventEntity>

    @Query(
        "SELECT * FROM bot_events WHERE botId = :botId AND consumedAt = 0 AND sequence > :afterSequence " +
            "ORDER BY sequence ASC LIMIT :limit",
    )
    suspend fun pendingAfter(botId: String, afterSequence: Long, limit: Int): List<BotEventEntity>

    @Query(
        "SELECT MAX(sequence) FROM bot_events WHERE botId = :botId AND originSessionId = :sessionId " +
            "AND kind IN ('UserInputReceived', 'ContextRestarted')",
    )
    suspend fun latestUserInputSequence(botId: String, sessionId: String): Long?

    @Query(
        "SELECT * FROM bot_events WHERE botId = :botId AND originSessionId = :sessionId " +
            "AND kind = 'ContextRestarted' ORDER BY sequence DESC LIMIT 1",
    )
    suspend fun latestContextRestart(botId: String, sessionId: String): BotEventEntity?

    @Query(
        "SELECT * FROM bot_events WHERE botId = :botId AND originSessionId = :sessionId " +
            "AND kind IN ('ContextRestarted', 'ConversationTaskDismissed') ORDER BY sequence DESC",
    )
    fun observeConversationTaskEvents(botId: String, sessionId: String): Flow<List<BotEventEntity>>

    @Query("SELECT * FROM bot_events WHERE botId = :botId AND consumedAt = 0 ORDER BY sequence ASC LIMIT :limit")
    fun observePending(botId: String, limit: Int): Flow<List<BotEventEntity>>

    /**
     * 页面投影用：当前作用域里带暂存候选标记的事件 payload。
     *
     * 候选本体是暂存区里的文件，没有独立的 Room 表；它与所属页面的唯一持久联系
     * 就是事件 payload 末尾的 `[staged=...]`。按作用域读 payload 是唯一能把
     * 别的 Bot 的候选挡在页面之外的办法。
     */
    @Query(
        "SELECT payloadRef FROM bot_events " +
            "WHERE botId = :botId AND originSessionId = :sessionId AND kind NOT IN ('TaskUserDecision','ExplicitDelegation','GoalPlanAccepted','GoalPlanControl','GoalPlanStep','GoalPlanReceipt','WatcherObservation') " +
            "AND payloadRef LIKE '%[staged=%'",
    )
    fun observeStagedPayloads(botId: String, sessionId: String): Flow<List<String>>

    @Query(
        "SELECT e.* FROM bot_events e JOIN bot_tasks t ON t.taskId = e.taskId AND t.botId = e.botId " +
            "AND t.originSessionId = e.originSessionId WHERE " + BOARD_TASK +
            " AND e.kind = 'TaskPublicationReady' ORDER BY e.sequence DESC",
    )
    fun observeReviewedPublications(botId: String, sessionId: String): Flow<List<BotEventEntity>>

    /** 消费确认：只把 consumedAt 从 0 改成时间戳，重复调用无副作用。 */
    @Query("UPDATE bot_events SET consumedAt = :at WHERE eventId = :eventId AND consumedAt = 0")
    suspend fun markConsumed(eventId: String, at: Long): Int

    @Query("SELECT MAX(sequence) FROM bot_events WHERE botId = :botId")
    suspend fun maxSequence(botId: String): Long?

    @Query("SELECT * FROM bot_events")
    suspend fun getAll(): List<BotEventEntity>

    /**
     * 保留策略：只删已消费且早于 cutoff 的。未消费的永不删除。
     *
     * 带暂存标记的行**不在**清理范围内：页面靠它找到候选，删掉就等于让一个
     * 仍 PENDING 的候选从页面上消失（文件还在磁盘上，用户却再也看不到）。
     * 这些行由 [consumedStagedBefore] + [deleteByIds] 在候选文件消失后收走。
     * 非终态任务的用户决定也保留：重跑会从账本恢复这条指令。
     * 任务仍在时保留审核事实，历史结果与工作区入口依赖这些记录。
     */
    @Query(
        "DELETE FROM bot_events WHERE consumedAt > 0 AND consumedAt < :cutoff " +
            "AND (kind NOT IN ('TaskExecutionTarget','TaskDeviceSelection','TaskDeviceReceipt') OR NOT EXISTS " +
            "(SELECT 1 FROM bot_tasks WHERE bot_tasks.taskId = bot_events.taskId)) " +
            "AND kind NOT IN ('ComputeExecOwner', 'ContextRestarted', 'ConversationTaskDismissed') " +
            "AND (kind != 'MessageHandoffRequest' OR NOT EXISTS (SELECT 1 FROM messages " +
            "WHERE messages.sessionId = bot_events.originSessionId AND messages.id = bot_events.eventId)) " +
            "AND (kind != 'MessageHandoffTask' OR NOT EXISTS (SELECT 1 FROM bot_tasks WHERE bot_tasks.taskId = bot_events.taskId)) " +
            "AND (kind != 'UserInputReceived' OR schemaVersion != " +
            AgentBotRepository.READ_ONLY_INPUT_SCHEMA_VERSION +
            " OR NOT EXISTS (SELECT 1 FROM messages WHERE messages.sessionId = bot_events.originSessionId " +
            "AND messages.id = substr(bot_events.dedupeKey, 7))) " +
            "AND (kind NOT IN ('ExplicitDelegation','GoalPlanAccepted','GoalPlanControl','GoalPlanStep','GoalPlanReceipt','GoalPlanDockHidden') " +
            "OR NOT EXISTS (SELECT 1 FROM bot_tasks WHERE bot_tasks.taskId = bot_events.taskId)) " +
            "AND (kind NOT IN ('TaskCancelled','TaskFailed') OR NOT EXISTS (SELECT 1 FROM bot_tasks " +
            "WHERE bot_tasks.taskId = bot_events.taskId AND " +
            "(bot_tasks.taskId GLOB 'bot-goal-single:*' OR bot_tasks.taskId GLOB 'explicit-delegation:bot-goal:*'))) " +
            "AND (kind != 'TaskAccepted' OR payloadRef = '' OR NOT EXISTS (SELECT 1 FROM bot_tasks WHERE bot_tasks.taskId = bot_events.taskId)) " +
            "AND (kind != 'TaskSteeringReceived' OR NOT EXISTS (SELECT 1 FROM bot_tasks WHERE bot_tasks.taskId = bot_events.taskId)) " +
            "AND (kind != 'ReviewReady' OR NOT EXISTS (SELECT 1 FROM bot_tasks WHERE bot_tasks.taskId = bot_events.taskId)) " +
            "AND ((kind != 'TaskUserDecision' AND (kind IN ('ExplicitDelegation', 'WatcherObservation') OR payloadRef NOT LIKE '%[staged=%')) " +
            "OR (kind = 'TaskUserDecision' AND NOT EXISTS (SELECT 1 FROM bot_tasks " +
            "WHERE bot_tasks.taskId = bot_events.taskId " +
            "AND bot_tasks.status NOT IN ('SUCCEEDED','PARTIAL','FAILED','CANCELLED','UNKNOWN'))))",
    )
    suspend fun deleteConsumedBefore(cutoff: Long): Int

    /**
     * 带暂存标记、已消费且早于 cutoff 的事件。
     *
     * 文件系统不在 SQL 的视野内，所以这里只负责"排出候选"，文件是否还在
     * 由调用方核对后再决定删哪几条。
     */
    @Query(
        "SELECT * FROM bot_events WHERE consumedAt > 0 AND consumedAt < :cutoff " +
            "AND kind NOT IN ('MessageHandoffRequest','MessageHandoffTask') " +
            "AND kind NOT IN ('TaskUserDecision','ExplicitDelegation','GoalPlanAccepted','GoalPlanControl','GoalPlanStep','GoalPlanReceipt','WatcherObservation') AND payloadRef LIKE '%[staged=%' " +
            "AND (kind != 'ReviewReady' OR NOT EXISTS (SELECT 1 FROM bot_tasks WHERE bot_tasks.taskId = bot_events.taskId))",
    )
    suspend fun consumedStagedBefore(cutoff: Long): List<BotEventEntity>

    /** 按 id 删除。只给"候选已不在暂存区"的引用清理用。 */
    @Query("DELETE FROM bot_events WHERE eventId IN (:eventIds)")
    suspend fun deleteByIds(eventIds: List<String>): Int

    @Query("DELETE FROM bot_events WHERE taskId = :taskId AND consumedAt > 0")
    suspend fun deleteConsumedByTask(taskId: String)

    @Query("DELETE FROM bot_events WHERE originSessionId = :sessionId")
    suspend fun deleteBySession(sessionId: String)

    @Query("DELETE FROM bot_events WHERE taskId IN (:taskIds)")
    suspend fun deleteByTasks(taskIds: List<String>)

    @Query("DELETE FROM bot_events")
    suspend fun deleteAll()
}

@Dao
interface ApprovalRequestDao {

    @Upsert
    suspend fun upsert(approval: ApprovalRequestEntity)

    @Upsert
    suspend fun upsertAll(approvals: List<ApprovalRequestEntity>)

    @Query("SELECT * FROM bot_approvals WHERE approvalId = :approvalId LIMIT 1")
    suspend fun getById(approvalId: String): ApprovalRequestEntity?

    @Query("SELECT * FROM bot_approvals WHERE taskId = :taskId ORDER BY createdAt DESC")
    suspend fun listByTask(taskId: String): List<ApprovalRequestEntity>

    @Query("SELECT * FROM bot_approvals WHERE status = 'PENDING' ORDER BY readyAt ASC")
    fun observePending(): Flow<List<ApprovalRequestEntity>>

    /**
     * 页面投影用：当前 assistant 与 canonical 会话的全部审批（含已结算）。
     *
     * 已结算的行不能丢：NEEDS_USER 的两条来源（审批通过待重跑 / 执行需要决策）
     * 只能靠"该任务有没有已结算批准且已无待审批"来区分。
     */
    @Query(
        "SELECT a.* FROM bot_approvals a WHERE a.originSessionId = :sessionId AND (a.botId = :botId OR EXISTS (" +
            "SELECT 1 FROM bot_tasks t WHERE t.taskId = a.taskId AND t.botId = a.botId AND " + BOARD_TASK +
            ")) ORDER BY a.readyAt ASC",
    )
    fun observeByScope(botId: String, sessionId: String): Flow<List<ApprovalRequestEntity>>

    @Query("SELECT * FROM bot_approvals WHERE status = 'PENDING'")
    suspend fun listPending(): List<ApprovalRequestEntity>

    /**
     * CAS 结算。截止时间和待审批状态必须在同一次写入中检查。
     */
    @Query(
        "UPDATE bot_approvals SET status = :status, resolvedAt = :at, decisionActor = :actor, decisionReason = :reason " +
            "WHERE approvalId = :approvalId AND status = 'PENDING' " +
            "AND (:status NOT IN ('APPROVED', 'DENIED', 'INVALIDATED') OR expiresAt <= 0 OR expiresAt > :at) " +
            "AND (:status != 'EXPIRED' OR (expiresAt > 0 AND expiresAt <= :at))",
    )
    suspend fun settle(approvalId: String, status: String, at: Long, actor: String, reason: String): Int

    @Query(
        "UPDATE bot_approvals SET status = 'INVALIDATED', resolvedAt = :at, " +
            "decisionActor = 'system', decisionReason = :reason " +
            "WHERE taskId = :taskId AND runId = :runId AND (status = 'PENDING' OR " +
            "(status = 'APPROVED' AND decisionReason = ''))",
    )
    suspend fun invalidateLiveAttempt(taskId: String, runId: String, at: Long, reason: String)

    @Query(
        "UPDATE bot_approvals SET decisionReason = 'consumed_for_resume' " +
            "WHERE approvalId = :approvalId AND taskId = :taskId AND taskRevision = :taskRevision " +
            "AND toolName = :toolName AND argumentsHash = :argumentsHash AND resourceVersion = :resourceVersion " +
            "AND status = 'APPROVED' AND decisionReason = ''",
    )
    suspend fun consumeApproved(
        approvalId: String,
        taskId: String,
        taskRevision: Int,
        toolName: String,
        argumentsHash: String,
        resourceVersion: String,
    ): Int

    /** 过期扫描：把超过 expiresAt 的 PENDING 标成 EXPIRED。 */
    @Query(
        "UPDATE bot_approvals SET status = 'EXPIRED', resolvedAt = :now, " +
            "decisionActor = 'system-expired', decisionReason = :reason " +
            "WHERE status = 'PENDING' AND expiresAt > 0 AND expiresAt <= :now",
    )
    suspend fun expireOverdue(now: Long, reason: String): Int

    @Query("SELECT * FROM bot_approvals")
    suspend fun getAll(): List<ApprovalRequestEntity>

    @Query("DELETE FROM bot_approvals WHERE taskId = :taskId")
    suspend fun deleteByTask(taskId: String)

    @Query("DELETE FROM bot_approvals WHERE originSessionId = :sessionId")
    suspend fun deleteBySession(sessionId: String)

    @Query("DELETE FROM bot_approvals WHERE taskId IN (:taskIds)")
    suspend fun deleteByTasks(taskIds: List<String>)

    @Query("DELETE FROM bot_approvals")
    suspend fun deleteAll()
}

@Dao
interface PublicationOutboxDao {

    @Upsert
    suspend fun upsert(item: PublicationOutboxEntity)

    @Upsert
    suspend fun upsertAll(items: List<PublicationOutboxEntity>)

    @Query("SELECT * FROM bot_publications WHERE publicationId = :publicationId ORDER BY itemIndex ASC")
    suspend fun listByPublication(publicationId: String): List<PublicationOutboxEntity>

    @Query(
        """
        SELECT m.id FROM bot_publications p
        JOIN messages m ON m.id = p.messageId AND m.sessionId = p.originSessionId
        WHERE p.botId = :botId AND p.originSessionId = :sessionId AND p.causeEventIds = :requestId
          AND p.status = 'COMMITTED' AND p.kind = 'TEXT' AND p.requestRevision > 0
          AND m.parentMessageId = :requestId AND m.role = 'ASSISTANT' AND m.deletedAt IS NULL AND m.superseded = 0
        ORDER BY m.commitSeq DESC, m.seq DESC, m.createdAt DESC, m.id DESC LIMIT 1
        """,
    )
    suspend fun handoffReplyId(botId: String, sessionId: String, requestId: String): String?


    // 已删除的回执也占用本轮身份。仅推进游标、没有写入消息的进度事件不算送达。
    @Query(
        """
        SELECT p.messageId FROM bot_publications p
        WHERE p.botId = :botId AND p.originSessionId = :sessionId AND p.status = 'COMMITTED'
          AND p.messageId <> '' AND (p.publicationId IN (:publicationIds) OR p.publicationId IN (
            SELECT 'pk:event=' || e.eventId || ':failure' FROM bot_events e
            WHERE e.taskId = :taskId AND e.runId = :runId AND e.kind = 'TaskFailed'
              AND e.botId = :botId AND e.originSessionId = :sessionId
          ))
        UNION ALL
        SELECT m.id FROM bot_live_progress g
        JOIN bot_live_tasks t ON t.taskId = g.taskId
        JOIN messages m ON m.id = g.eventId AND m.sessionId = t.originSessionId
        WHERE t.botId = :botId AND t.originSessionId = :sessionId
          AND g.taskId = :taskId AND g.runId = :runId AND g.deliveredAt IS NOT NULL
          AND g.kind IN ('COMPLETED', 'FAILED', 'CANCELLED', 'UNKNOWN')
          AND m.role = 'ASSISTANT' AND m.replyToMessageId = t.requestMessageId
        LIMIT 1
        """,
    )
    suspend fun terminalReceiptId(botId: String, sessionId: String, taskId: String, runId: String, publicationIds: List<String>): String?

    @Query(
        """
        WITH visible_user AS (
            SELECT m.id
            FROM messages m
            WHERE m.id IN (:messageIds) AND m.sessionId = :sessionId
              AND m.deletedAt IS NULL AND m.superseded = 0 AND m.role = 'USER'
              AND EXISTS (
                  SELECT 1 FROM bot_events e
                  WHERE e.dedupeKey = 'input:' || m.id AND e.kind = 'UserInputReceived'
                    AND e.botId = :botId AND e.originSessionId = :sessionId
              )
              AND NOT EXISTS (
                  SELECT 1 FROM bot_live_inputs i WHERE i.messageId = m.id
                    AND (i.botId <> :botId OR i.originSessionId <> :sessionId OR i.spaceId <> :spaceId)
              )
              AND NOT EXISTS (
                  SELECT 1 FROM bot_live_commands c WHERE c.sourceMessageId = m.id
              )
              AND NOT EXISTS (
                  SELECT 1 FROM bot_tasks t
                  WHERE t.originSessionId = :sessionId AND t.requestMessageId = m.id
              )
        )
        SELECT id FROM visible_user
        UNION ALL
        SELECT m.id FROM bot_publications p
        JOIN messages m ON m.id = p.messageId
        JOIN visible_user u ON u.id = p.causeEventIds AND u.id = m.parentMessageId
        WHERE p.messageId IN (:messageIds) AND p.botId = :botId AND p.originSessionId = :sessionId
          AND p.status = 'COMMITTED' AND p.kind = 'TEXT' AND p.requestRevision > 0
          AND m.sessionId = :sessionId AND m.deletedAt IS NULL AND m.superseded = 0 AND m.role = 'ASSISTANT'
          AND m.modelId IS NOT NULL AND m.modelId <> ''
          AND NOT EXISTS (
              SELECT 1 FROM agent_messages d WHERE d.id = 'local-user:' || m.id AND d.localUserDelivery = 1
          )
        """,
    )
    suspend fun casualContextMessageIds(botId: String, sessionId: String, spaceId: String, messageIds: List<String>): List<String>

    @Query(
        """
        SELECT EXISTS (
            SELECT 1 FROM bot_publications p
            JOIN messages m ON m.id = p.messageId AND m.sessionId = p.originSessionId
            JOIN messages u ON u.id = m.parentMessageId AND u.id = p.causeEventIds AND u.sessionId = m.sessionId
            WHERE p.messageId = :messageId AND p.botId = :botId AND p.originSessionId = :sessionId
              AND p.status = 'COMMITTED' AND p.kind = 'TEXT' AND p.requestRevision > 0
              AND m.deletedAt IS NULL AND m.superseded = 0 AND m.role = 'ASSISTANT' AND m.modelId IS NOT NULL AND m.modelId <> ''
              AND u.deletedAt IS NULL AND u.superseded = 0 AND u.role = 'USER'
              AND NOT EXISTS (
                  SELECT 1 FROM bot_live_inputs i WHERE i.messageId = u.id
                    AND (i.botId <> :botId OR i.originSessionId <> :sessionId OR i.spaceId <> :spaceId)
              )
              AND NOT EXISTS (
                  SELECT 1 FROM agent_messages d WHERE d.id = 'local-user:' || m.id AND d.localUserDelivery = 1
              )
        )
        """,
    )
    suspend fun isPublishedGoalDraft(botId: String, sessionId: String, spaceId: String, messageId: String): Boolean

    @Query("SELECT * FROM bot_publications WHERE status = 'PENDING' ORDER BY createdAt ASC")
    suspend fun listPending(): List<PublicationOutboxEntity>

    @Query("UPDATE bot_publications SET status = :status, messageId = :messageId WHERE id = :id AND status = 'PENDING'")
    suspend fun markCommitted(id: String, status: String, messageId: String): Int

    /** 新输入到达时，把旧批次里还没发的标成 SUPERSEDED。已发的条目不动。 */
    @Query("UPDATE bot_publications SET status = 'SUPERSEDED' WHERE publicationId = :publicationId AND status = 'PENDING'")
    suspend fun supersedePending(publicationId: String): Int

    @Query("SELECT * FROM bot_publications")
    suspend fun getAll(): List<PublicationOutboxEntity>

    @Query("DELETE FROM bot_publications WHERE originSessionId = :sessionId")
    suspend fun deleteBySession(sessionId: String)

    @Query("DELETE FROM bot_publications")
    suspend fun deleteAll()
}

@Dao
interface BotBindingDao {
    @androidx.room.Insert(onConflict = androidx.room.OnConflictStrategy.IGNORE)
    suspend fun insertInitial(binding: BotBindingEntity): Long

    @Upsert
    suspend fun upsert(binding: BotBindingEntity)

    @Upsert
    suspend fun upsertAll(bindings: List<BotBindingEntity>)

    @Query("SELECT * FROM bot_bindings WHERE botId = :botId LIMIT 1")
    suspend fun getById(botId: String): BotBindingEntity?

    @Query("SELECT * FROM bot_bindings WHERE enabled = 1")
    suspend fun listEnabled(): List<BotBindingEntity>

    @Query("SELECT * FROM bot_bindings")
    fun observeAll(): Flow<List<BotBindingEntity>>

    @Query("SELECT * FROM bot_bindings")
    suspend fun getAll(): List<BotBindingEntity>

    @Query("SELECT * FROM bot_bindings WHERE canonicalAgentSessionId = :sessionId")
    suspend fun listBySession(sessionId: String): List<BotBindingEntity>

    @Query("SELECT * FROM bot_bindings WHERE assistantId = :assistantId")
    suspend fun listByAssistant(assistantId: String): List<BotBindingEntity>

    @Query("DELETE FROM bot_bindings WHERE canonicalAgentSessionId = :sessionId")
    suspend fun deleteBySession(sessionId: String)

    @Query("DELETE FROM bot_bindings WHERE assistantId = :assistantId")
    suspend fun deleteByAssistant(assistantId: String)

    @Query("DELETE FROM bot_bindings")
    suspend fun deleteAll()
}
