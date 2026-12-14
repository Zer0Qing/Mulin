package io.zer0.muse.data.media

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

data class ChatMediaReferenceRow(val imageUrlsJson: String, val videoFileUri: String?)

/**
 * Room DAO for persisted Media Studio generation tasks and generated assets.
 *
 * 备份要整表导出与清空，入口数因此超过接口阈值；每个入口对应一种独立的 SQL 语义，
 * 合并只会让调用方猜不到副作用。
 */
@Dao
@Suppress("TooManyFunctions")
interface MediaGenDao {
    @Query(
        """
        SELECT * FROM media_gen_tasks
        WHERE status != 'DISMISSED' AND (hiddenFromRecent = 0 OR status IN ('QUEUED', 'RUNNING'))
        ORDER BY createdAt DESC LIMIT 100
        """,
    )
    fun observeAllTasks(): Flow<List<MediaGenTaskEntity>>

    @Query("SELECT * FROM media_gen_tasks WHERE hiddenFromRecent = 1 AND status != 'DISMISSED' ORDER BY updatedAt DESC, id")
    fun observeHiddenTasks(): Flow<List<MediaGenTaskEntity>>

    @Query("SELECT * FROM media_gen_tasks WHERE status IN ('QUEUED', 'RUNNING') ORDER BY createdAt DESC")
    fun observeActiveTasks(): Flow<List<MediaGenTaskEntity>>

    @Query(
        """
        SELECT * FROM media_gen_assets
        WHERE (:kind = '' OR kind = :kind) AND (:favorites = 0 OR favorite = 1)
        ORDER BY createdAt DESC, id DESC LIMIT :limit
        """,
    )
    fun observeGallery(kind: String, favorites: Boolean, limit: Int): Flow<List<MediaGenAssetEntity>>

    @Query(
        """
        SELECT * FROM media_gen_tasks WHERE hiddenFromRecent = 0 AND status IN ('FAILED', 'CANCELLED')
            AND (:kind = '' OR kind = :kind)
        ORDER BY createdAt DESC, id DESC LIMIT :limit
        """,
    )
    fun observeRecoverableTasks(kind: String, limit: Int): Flow<List<MediaGenTaskEntity>>

    @Query(
        """
        SELECT * FROM media_gen_tasks
        WHERE source = 'studio' AND status = 'SUCCEEDED' AND hiddenFromRecent = 0
            AND (:kind = '' OR kind = :kind)
        ORDER BY updatedAt DESC, id DESC LIMIT :limit
        """,
    )
    fun observeStudioHistory(kind: String, limit: Int): Flow<List<MediaGenTaskEntity>>

    @Query("SELECT * FROM media_gen_assets ORDER BY createdAt DESC LIMIT 200")
    fun observeAllAssets(): Flow<List<MediaGenAssetEntity>>

    @Query(
        """
        SELECT * FROM media_gen_assets
        WHERE :query = '' OR prompt GLOB :query OR modelId GLOB :query
        ORDER BY createdAt DESC, id DESC LIMIT :limit
        """,
    )
    fun observeAssetPage(query: String, limit: Int): Flow<List<MediaGenAssetEntity>>

    @Query("SELECT * FROM media_gen_assets WHERE id = :id")
    fun observeAsset(id: String): Flow<MediaGenAssetEntity?>

    @Query("SELECT * FROM media_gen_tasks WHERE id = :id")
    suspend fun getTaskById(id: String): MediaGenTaskEntity?

    @Transaction
    @Query("SELECT * FROM media_gen_tasks WHERE id = :id")
    fun observeTaskWithAssets(id: String): Flow<MediaTaskWithAssets?>

    // Include escaped JSON so restored numbers can be matched after decoding.
    @Query(
        """
        SELECT * FROM media_gen_tasks
        WHERE id = :number OR (
            kind = 'VIDEO' AND (
                instr(paramsJson, :encodedNumber) > 0 OR instr(paramsJson, char(92)) > 0
            )
        )
        ORDER BY createdAt DESC, id ASC
        """,
    )
    fun observeTaskNumberCandidates(number: String, encodedNumber: String): Flow<List<MediaGenTaskEntity>>

    @Transaction
    @Query("SELECT * FROM media_gen_tasks WHERE id = :id")
    suspend fun getTaskWithAssets(id: String): MediaTaskWithAssets?

    @Query("SELECT * FROM media_gen_assets WHERE id = :id")
    suspend fun getAssetById(id: String): MediaGenAssetEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTask(task: MediaGenTaskEntity)

    @Query(
        "UPDATE media_gen_tasks SET status = :status, errorMessage = :errorMessage, updatedAt = MAX(:updatedAt, updatedAt + 1) WHERE id = :id",
    )
    suspend fun updateTaskStatus(id: String, status: String, errorMessage: String?, updatedAt: Long)

    @Query(
        """
        UPDATE media_gen_tasks
        SET status = 'RUNNING', errorMessage = NULL, updatedAt = MAX(:now, updatedAt + 1),
            elapsedSeconds = CASE WHEN :resetElapsed THEN 0 ELSE elapsedSeconds END
        WHERE id = :id AND updatedAt = :expectedUpdatedAt AND hiddenFromRecent = 0 AND status IN ('FAILED', 'CANCELLED')
        """,
    )
    suspend fun claimTaskRetry(id: String, expectedUpdatedAt: Long, now: Long, resetElapsed: Boolean): Int

    @Query(
        """
        UPDATE media_gen_tasks
        SET hiddenFromRecent = :hidden, updatedAt = MAX(:now, updatedAt + 1)
        WHERE id = :id AND updatedAt = :expectedUpdatedAt AND hiddenFromRecent != :hidden
            AND status != 'DISMISSED' AND (:hidden = 0 OR status IN ('FAILED', 'CANCELLED'))
        """,
    )
    suspend fun setTaskHidden(id: String, expectedUpdatedAt: Long, hidden: Boolean, now: Long): Int

    @Query(
        "UPDATE media_gen_tasks SET elapsedSeconds = :elapsedSeconds, updatedAt = MAX(:updatedAt, updatedAt) WHERE id = :id AND status = 'RUNNING'",
    )
    suspend fun updateTaskProgress(id: String, elapsedSeconds: Int, updatedAt: Long)

    @Query(
        "UPDATE media_gen_tasks SET paramsJson = :paramsJson, updatedAt = MAX(:updatedAt, updatedAt) WHERE id = :id AND status = 'RUNNING'",
    )
    suspend fun updateRunningTaskParams(id: String, paramsJson: String, updatedAt: Long): Int

    @Query(
        "UPDATE media_gen_tasks SET paramsJson = :paramsJson, updatedAt = MAX(:updatedAt, updatedAt + 1) WHERE id = :id AND kind = 'VIDEO' AND status IN ('RUNNING', 'CANCELLED')",
    )
    suspend fun checkpointVideoTask(id: String, paramsJson: String, updatedAt: Long): Int

    @Query(
        "UPDATE media_gen_tasks SET status = :status, errorMessage = :errorMessage, updatedAt = MAX(:updatedAt, updatedAt + 1) WHERE id = :id AND status = 'RUNNING'",
    )
    suspend fun finishRunningTask(id: String, status: String, errorMessage: String?, updatedAt: Long): Int

    @Query(
        "UPDATE media_gen_tasks SET status = 'FAILED', errorMessage = :errorMessage, " +
            "updatedAt = MAX(:updatedAt, updatedAt + 1) WHERE status IN ('QUEUED', 'RUNNING')",
    )
    suspend fun markRunningTasksInterrupted(errorMessage: String, updatedAt: Long)

    @Query("DELETE FROM media_gen_tasks WHERE id = :id")
    suspend fun deleteTask(id: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAssets(assets: List<MediaGenAssetEntity>)

    @Transaction
    suspend fun finishRunningTaskWithAssets(
        id: String,
        assets: List<MediaGenAssetEntity>,
        updatedAt: Long,
        saveError: String? = null,
    ): Boolean {
        val status = if (saveError == null) MediaGenTaskEntity.STATUS_SUCCEEDED else MediaGenTaskEntity.STATUS_FAILED
        if (finishRunningTask(id, status, saveError, updatedAt) != 1) return false
        insertAssets(assets)
        return true
    }

    @Query("UPDATE media_gen_assets SET favorite = NOT favorite WHERE id = :id")
    suspend fun toggleAssetFavorite(id: String)

    @Query("UPDATE media_gen_assets SET favorite = :favorite WHERE id = :id")
    suspend fun setAssetFavorite(id: String, favorite: Boolean)

    @Query(
        "DELETE FROM media_gen_assets WHERE id = :id AND localPath = :localPath " +
            "AND thumbnailPath IS :thumbnailPath AND createdAt = :createdAt",
    )
    suspend fun deleteAsset(id: String, localPath: String, thumbnailPath: String?, createdAt: Long): Int

    @Query(
        "SELECT EXISTS(SELECT 1 FROM media_gen_assets WHERE id != :assetId " +
            "AND (localPath = :path OR thumbnailPath = :path)) " +
            "OR EXISTS(SELECT 1 FROM media_gen_tasks WHERE referenceImagePath = :path)",
    )
    suspend fun isMediaFileReferencedElsewhere(assetId: String, path: String): Boolean

    @Query(
        "SELECT imageUrlsJson, videoFileUri FROM messages " +
            "WHERE instr(imageUrlsJson, :fileName) > 0 OR instr(videoFileUri, :fileName) > 0 " +
            "OR instr(imageUrlsJson, :encodedFileName) > 0 OR instr(videoFileUri, :encodedFileName) > 0",
    )
    suspend fun findChatMediaReferences(fileName: String, encodedFileName: String): List<ChatMediaReferenceRow>

    // 备份导出用：按 createdAt 升序保证两次导出的行顺序一致，便于对比差异。
    @Query("SELECT * FROM media_gen_tasks ORDER BY createdAt ASC")
    suspend fun getAllTasks(): List<MediaGenTaskEntity>

    @Query("SELECT * FROM media_gen_assets ORDER BY createdAt ASC")
    suspend fun getAllAssets(): List<MediaGenAssetEntity>

    // 备份恢复前整表清空，避免残留旧行与新快照混合。
    @Query("DELETE FROM media_gen_tasks")
    suspend fun deleteAllTasks()

    @Query("DELETE FROM media_gen_assets")
    suspend fun deleteAllAssets()
}
