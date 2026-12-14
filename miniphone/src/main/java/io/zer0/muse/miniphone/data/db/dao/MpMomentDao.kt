package io.zer0.muse.miniphone.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import io.zer0.muse.miniphone.data.db.entity.MpMomentEntity
import kotlinx.coroutines.flow.Flow

/** 动态时间线的读写。 */
@Dao
interface MpMomentDao {
    /** 倒序翻页(新 → 旧):[offset] = 已加载条数。本机用户的完整时间线不过滤可见范围。 */
    @Query("SELECT * FROM mp_moment ORDER BY createdAt DESC, id DESC LIMIT :limit OFFSET :offset")
    suspend fun pageTimeline(limit: Int, offset: Int): List<MpMomentEntity>

    /**
     * 按读者过滤的一页:公开动态 + 明确包含该读者的动态。
     *
     * 用逗号包住两端，按字面值匹配完整 id,避免 "c1" 误命中 "c10";
     * 空串(公开)单独放行。本机用户自己的完整时间线仍走 [pageTimeline]。
     */
    @Query(
        "SELECT * FROM mp_moment WHERE visibleToJson = '' " +
            "OR instr(',' || visibleToJson || ',', ',' || :viewerId || ',') > 0 " +
            "ORDER BY createdAt DESC, id DESC LIMIT :limit OFFSET :offset",
    )
    suspend fun pageTimelineForViewer(viewerId: String, limit: Int, offset: Int): List<MpMomentEntity>

    /** 只要某个作者的一页动态(新 → 旧):「我的朋友圈」用它把别人的动态拦在查询层。 */
    @Query(
        "SELECT * FROM mp_moment WHERE authorId = :authorId " +
            "ORDER BY createdAt DESC, id DESC LIMIT :limit OFFSET :offset",
    )
    suspend fun pageTimelineByAuthor(authorId: String, limit: Int, offset: Int): List<MpMomentEntity>

    @Query("SELECT * FROM mp_moment ORDER BY createdAt DESC, id DESC")
    fun observeTimeline(): Flow<List<MpMomentEntity>>

    /** 只观察某个角色发的动态(角色主页用)。 */
    @Query("SELECT * FROM mp_moment WHERE authorId = :authorId ORDER BY createdAt DESC, id DESC")
    fun observeByAuthor(authorId: String): Flow<List<MpMomentEntity>>

    @Query("SELECT * FROM mp_moment WHERE id = :momentId LIMIT 1")
    suspend fun getMoment(momentId: String): MpMomentEntity?

    /** 某个角色最近发的一条动态;没发过则 null。 */
    @Query("SELECT * FROM mp_moment WHERE authorId = :authorId ORDER BY createdAt DESC, id DESC LIMIT 1")
    suspend fun lastMomentByAuthor(authorId: String): MpMomentEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(moment: MpMomentEntity)

    @Query("DELETE FROM mp_moment WHERE id = :momentId")
    suspend fun delete(momentId: String)

    @Query("SELECT COUNT(*) FROM mp_moment")
    suspend fun count(): Int
}
