package io.zer0.memory.summary

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/**
 * 上下文检查点 DAO。
 *
 * 一个会话至多一条检查点（覆盖式写入），所以没有"列表/分页"类查询——
 * 读取方永远只关心"这个会话当前的边界在哪、摘要是什么"。
 */
@Dao
interface ContextCheckpointDao {

    /** 写入/覆盖检查点。 */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ContextCheckpointEntity)

    /** 读取某会话的检查点（没有则返回 null；包含已失效记录，调用方按 invalidatedAt 判定）。 */
    @Query("SELECT * FROM context_checkpoints WHERE session_id = :sessionId")
    suspend fun get(sessionId: String): ContextCheckpointEntity?

    /**
     * 标记检查点失效（不物理删除，保留给界面说明"旧摘要为什么不能用"）。
     *
     * @return 受影响行数；0 表示没有检查点或已经失效过
     */
    @Query(
        "UPDATE context_checkpoints SET invalidated_at = :invalidatedAt, invalid_reason = :reason " +
            "WHERE session_id = :sessionId AND invalidated_at IS NULL",
    )
    suspend fun markInvalid(sessionId: String, invalidatedAt: Long, reason: String): Int

    /**
     * 消息删除/编辑后的失效判定：只要被删/被编辑消息的 seq 落在摘要覆盖范围内
     * （[firstAffectedSeq] <= covered_seq），整份摘要就不能再代表当前历史。
     *
     * 用一条 UPDATE 完成"先查再改"，避免读-改-写竞态；已经失效的行不重复写。
     */
    @Query(
        "UPDATE context_checkpoints SET invalidated_at = :invalidatedAt, invalid_reason = :reason " +
            "WHERE session_id = :sessionId AND invalidated_at IS NULL AND covered_seq >= :firstAffectedSeq",
    )
    suspend fun invalidateIfCovered(sessionId: String, firstAffectedSeq: Long, invalidatedAt: Long, reason: String): Int

    /** 删除某会话的检查点（会话被删除 / 历史被清空 / 检查点被判定作废时调用）。 */
    @Query("DELETE FROM context_checkpoints WHERE session_id = :sessionId")
    suspend fun deleteById(sessionId: String)

    /** 清空全部（备份恢复覆盖写入前调用）。 */
    @Query("DELETE FROM context_checkpoints")
    suspend fun deleteAll()

    /** 备份导出用。 */
    @Query("SELECT * FROM context_checkpoints")
    suspend fun getAll(): List<ContextCheckpointEntity>
}
