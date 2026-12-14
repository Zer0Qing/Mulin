package io.zer0.muse.ui.translate

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface TranslateHistoryDao {
    @Query("SELECT * FROM translate_history ORDER BY created_at DESC LIMIT :limit")
    fun observeRecent(limit: Int = 100): Flow<List<TranslateHistoryEntity>>

    // v1.0.30 gap4.3: 翻译收藏夹
    @Query("SELECT * FROM translate_history WHERE favorite = 1 ORDER BY created_at DESC")
    fun observeFavorites(): Flow<List<TranslateHistoryEntity>>

    @Query(
        "SELECT * FROM translate_history WHERE source_text LIKE '%' || :keyword || '%' OR translated_text LIKE '%' || :keyword || '%' ORDER BY created_at DESC LIMIT :limit",
    )
    suspend fun search(keyword: String, limit: Int = 50): List<TranslateHistoryEntity>

    @Query(
        """
        SELECT * FROM translate_history
        WHERE (NOT :favoritesOnly OR favorite = 1)
          AND (instr(lower(source_text), lower(:keyword)) > 0
            OR instr(lower(translated_text), lower(:keyword)) > 0)
        ORDER BY created_at DESC, id DESC
        """,
    )
    fun observeHistoryMatches(keyword: String, favoritesOnly: Boolean): Flow<List<TranslateHistoryEntity>>

    @Query("SELECT id, created_at AS createdAt, favorite FROM translate_history ORDER BY id")
    suspend fun readDeletionRows(): List<TranslateHistoryDeletionRow>

    @Query("DELETE FROM translate_history WHERE :includeFavorites OR favorite = 0")
    suspend fun deleteHistoryInScope(includeFavorites: Boolean)

    @Transaction
    suspend fun deleteIfMatching(expected: List<TranslateHistoryDeletionRow>, includeFavorites: Boolean): TranslateHistoryDeletionResult {
        // Keep the scope check and delete in the same transaction as concurrent writers.
        val current = readDeletionRows()
        if (current != expected) return TranslateHistoryDeletionResult.Changed(current)
        deleteHistoryInScope(includeFavorites)
        return TranslateHistoryDeletionResult.Deleted
    }

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: TranslateHistoryEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAll(entities: List<TranslateHistoryEntity>)

    @Query("SELECT * FROM translate_history WHERE id = :id")
    suspend fun findHistoryItem(id: String): TranslateHistoryEntity?

    @Transaction
    suspend fun deleteConfirmedHistoryItem(expected: TranslateHistoryEntity): Boolean {
        if (findHistoryItem(expected.id) != expected) return false
        delete(expected.id)
        return true
    }

    @Query("DELETE FROM translate_history WHERE id = :id")
    suspend fun delete(id: String)

    @Query("DELETE FROM translate_history")
    suspend fun deleteAll()

    /** P0-10: 备份导出用 — 全量读取。 */
    @Query("SELECT * FROM translate_history")
    suspend fun getAll(): List<TranslateHistoryEntity>

    @Query("SELECT COUNT(*) FROM translate_history")
    suspend fun count(): Int

    // v1.0.30 gap4.3: 收藏 / 取消收藏
    @Query("UPDATE translate_history SET favorite = :favorite WHERE id = :id AND favorite != :favorite")
    suspend fun setFavorite(id: String, favorite: Boolean): Int
}
