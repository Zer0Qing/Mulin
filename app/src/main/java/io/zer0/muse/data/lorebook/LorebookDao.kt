package io.zer0.muse.data.lorebook

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import io.zer0.common.ProcessWriteGate
import kotlinx.coroutines.flow.Flow

/**
 * Lorebook DAO — Phase 8.5。
 * - observeAll: 全部世界书(管理页用,按 sortIndex + name 排序)
 * - observeEnabled: 仅启用的(注入时用)
 * - getByIds: 按 id 列表查(Assistant 绑定的)
 */
@Dao
interface LorebookDao {
    @Query("SELECT * FROM lorebooks ORDER BY priority DESC, name ASC")
    fun observeAll(): Flow<List<LorebookEntity>>

    @Query("SELECT * FROM lorebooks WHERE enabled = 1 ORDER BY priority DESC, name ASC")
    fun observeEnabled(): Flow<List<LorebookEntity>>

    @Query("SELECT * FROM lorebooks WHERE id IN (:ids) AND enabled = 1 ORDER BY priority DESC, name ASC")
    suspend fun getByIdsEnabled(ids: List<String>): List<LorebookEntity>

    @Transaction
    suspend fun resolveEnabled(ids: List<String>): List<LorebookEntity> {
        val explicitlyBound = ids.distinct().chunked(LorebookRepository.DAO_BATCH_SIZE).flatMap { getByIdsEnabled(it) }
        val memberIds = explicitlyBound.filter { LorebookRepository.isVolume(it.id) }
            .flatMap { LorebookRepository.parseKeywords(it.keywordsJson) }
            .filterNot { LorebookRepository.isVolume(it) }
            .distinct()
        return (explicitlyBound.filterNot { LorebookRepository.isVolume(it.id) } +
            memberIds.chunked(LorebookRepository.DAO_BATCH_SIZE).flatMap { getByIdsEnabled(it) })
            .distinctBy { it.id }
    }

    @Query("SELECT * FROM lorebooks WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): LorebookEntity?

    @Upsert
    suspend fun upsert(entity: LorebookEntity)

    @Delete
    suspend fun delete(entity: LorebookEntity)

    @Query("DELETE FROM lorebooks WHERE id = :id")
    suspend fun deleteById(id: String)

    @Transaction
    suspend fun saveIfCurrent(original: LorebookEntity?, entry: LorebookEntity, generation: Long): Boolean {
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return false
        val current = getById(entry.id)
        if (current?.copy(updatedAt = entry.updatedAt) == entry) return true
        if (current != original) return false
        upsert(entry)
        return true
    }

    @Transaction
    suspend fun deleteIfCurrent(original: LorebookEntity, generation: Long): Boolean {
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return false
        val current = getById(original.id) ?: return true
        if (current != original) return false
        deleteById(original.id)
        return true
    }

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(entities: List<LorebookEntity>)

    @Query("SELECT * FROM lorebooks")
    suspend fun getAll(): List<LorebookEntity>

    @Query("DELETE FROM lorebooks")
    suspend fun deleteAll()
}
