package io.zer0.muse.miniphone.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import io.zer0.muse.miniphone.data.db.entity.MpMomentDispatchEntity

/** 角色动态触发事件账本:事件去重与短窗口防重复发帖都落在这张表。 */
@Dao
interface MpMomentDispatchDao {
    /**
     * 尝试登记一次触发事件。
     *
     * 事件 key 或窗口 key 任一已存在时返回 -1(Room 的 IGNORE 语义),调用方据此放弃本轮生成。
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(dispatch: MpMomentDispatchEntity): Long

    @Query("SELECT * FROM mp_moment_dispatch WHERE dedupeKey = :dedupeKey LIMIT 1")
    suspend fun find(dedupeKey: String): MpMomentDispatchEntity?

    @Query("SELECT COUNT(*) FROM mp_moment_dispatch")
    suspend fun count(): Int

    /** 只保留最近的触发记录,避免账本无限增长。 */
    @Query("DELETE FROM mp_moment_dispatch WHERE createdAt < :beforeMillis")
    suspend fun pruneBefore(beforeMillis: Long): Int
}
