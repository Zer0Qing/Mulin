package io.zer0.muse.data.subagent

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/**
 * v1.0.53: 子 agent 线程 DAO。
 */
@Dao
interface SubagentThreadDao {

    @Query("SELECT * FROM subagent_threads WHERE threadId = :threadId")
    suspend fun getById(threadId: String): SubagentThreadEntity?

    @Query("SELECT * FROM subagent_threads WHERE parentSessionId = :sessionId AND status = 'open' ORDER BY updatedAt DESC")
    suspend fun listOpenBySession(sessionId: String): List<SubagentThreadEntity>

    @Query("SELECT threadId FROM subagent_threads WHERE parentSessionId = :sessionId AND instr(threadId, :prefix) = 1")
    suspend fun listThreadIdsWithPrefix(sessionId: String, prefix: String): List<String>

    @Query("DELETE FROM subagent_threads WHERE parentSessionId = :sessionId AND instr(threadId, :prefix) = 1")
    suspend fun deleteThreadsWithPrefix(sessionId: String, prefix: String)

    /** 某根任务下的全部子线程；用于重启后还原父任务-子任务链。 */
    @Query("SELECT * FROM subagent_threads WHERE parentTaskId = :parentTaskId ORDER BY createdAt ASC")
    suspend fun listByParentTask(parentTaskId: String): List<SubagentThreadEntity>

    @Query("SELECT * FROM subagent_threads WHERE status = 'open' ORDER BY updatedAt DESC")
    suspend fun listAllOpen(): List<SubagentThreadEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: SubagentThreadEntity)

    @Query("UPDATE subagent_threads SET status = 'closed', updatedAt = :now WHERE threadId = :threadId")
    suspend fun close(threadId: String, now: Long = System.currentTimeMillis())

    @Query("DELETE FROM subagent_threads WHERE threadId = :threadId")
    suspend fun delete(threadId: String)

    /** P0-10: 备份导出用 — 全量读取。 */
    @Query("SELECT * FROM subagent_threads")
    suspend fun getAll(): List<SubagentThreadEntity>

    /** P0-10: 备份恢复用 — 全量清空。 */
    @Query("DELETE FROM subagent_threads")
    suspend fun deleteAll()
}
