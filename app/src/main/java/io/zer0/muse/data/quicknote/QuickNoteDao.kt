package io.zer0.muse.data.quicknote

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/**
 * v1.0.17: 快速记录 DAO。
 *
 * 通过 deleted 标记区分正常记录与回收站:
 *  - [observeActive]: 正常列表(deleted=0)
 *  - [observeTrash]: 回收站(deleted=1)
 *
 * 标签使用转换后的列表逐项匹配，避免通配符和标签前缀误命中。
 *
 * v1.0.18: 增加 folder 相关查询([observeByFolder] / [observeFolders])。
 */
@Dao
interface QuickNoteDao {
    /** 观察正常记录列表(置顶在前,其次按 updatedAt 降序)。 */
    @Query("SELECT * FROM quick_notes WHERE deleted = 0 ORDER BY pinned DESC, updated_at DESC, id ASC LIMIT :limit")
    fun observeActive(limit: Int = 100): Flow<List<QuickNoteEntity>>

    @Query("SELECT * FROM quick_notes WHERE deleted = 0 ORDER BY pinned DESC, updated_at DESC, id ASC")
    suspend fun getActiveForExport(): List<QuickNoteEntity>

    /**
     * v1.0.18: 按文件夹观察记录(置顶在前,其次按 updatedAt 降序)。
     * 用于文件夹筛选,空串 folder 返回未分类记录。
     */
    @Query("SELECT * FROM quick_notes WHERE deleted = 0 AND folder = :folder ORDER BY pinned DESC, updated_at DESC, id ASC")
    fun observeByFolder(folder: String): Flow<List<QuickNoteEntity>>

    /**
     * v1.0.18: 观察所有非空文件夹(去重,用于侧边栏/筛选条展示)。
     */
    @Query("SELECT DISTINCT folder FROM quick_notes WHERE deleted = 0 AND folder != ''")
    fun observeFolders(): Flow<List<String>>

    @Query("SELECT DISTINCT tags FROM quick_notes WHERE deleted = 0")
    fun observeActiveTags(): Flow<List<String>>

    @Query(
        "SELECT * FROM quick_notes WHERE deleted = 0 AND (:folder IS NULL OR folder = :folder) " +
            "ORDER BY pinned DESC, updated_at DESC, id ASC LIMIT :limit OFFSET :offset",
    )
    suspend fun activePage(folder: String?, limit: Int, offset: Int): List<QuickNoteEntity>

    @Query(
        """
        SELECT COUNT(*) FROM quick_notes AS n JOIN quick_notes AS target ON target.id = :id
        WHERE n.deleted = 0 AND target.deleted = 0 AND
            (n.pinned > target.pinned OR (n.pinned = target.pinned AND
            (n.updated_at > target.updated_at OR (n.updated_at = target.updated_at AND n.id <= target.id))))
    """,
    )
    suspend fun positionOfActive(id: String): Int

    /** 同一快照内分批扫描，保留非 ASCII 大小写、精确标签和原有相关度排序。 */
    @Transaction
    suspend fun search(
        keyword: String?,
        tag: String?,
        limit: Int = 50,
        folder: String? = null,
        rank: Boolean = false,
    ): List<QuickNoteEntity> {
        if (limit <= 0) return emptyList()
        val kw = keyword.orEmpty().lowercase().takeUnless { it.isBlank() }
        val exact = tag?.trim()?.takeIf { it.isNotEmpty() }
        if (kw == null && exact == null) return activePage(folder, limit, 0)
        val result = mutableListOf<QuickNoteEntity>()
        val order = compareByDescending<Pair<QuickNoteEntity, Int>> { it.second }
            .thenByDescending { it.first.pinned }.thenByDescending { it.first.updatedAt }.thenBy { it.first.id }
        val best = java.util.PriorityQueue(order.reversed())
        var offset = 0
        do {
            val page = activePage(folder, 100, offset)
            for (note in page) {
                if (exact != null && note.tags.none { it.equals(exact, ignoreCase = true) }) continue
                val score = if (kw == null) 0 else note.searchScore(kw)
                if (kw != null && score == 0) continue
                if (rank && kw != null) {
                    best.add(note to score)
                    if (best.size > limit) best.poll()
                } else {
                    result.add(note)
                    if (result.size == limit) return result
                }
            }
            offset += page.size
        } while (page.size == 100)
        return if (best.isEmpty()) result else best.sortedWith(order).map { it.first }
    }

    /** 观察回收站列表(按删除时间降序)。 */
    @Query("SELECT * FROM quick_notes WHERE deleted = 1 ORDER BY deleted_at DESC")
    fun observeTrash(): Flow<List<QuickNoteEntity>>

    /** 根据 id 获取单条记录(含已删除)。 */
    @Query("SELECT * FROM quick_notes WHERE id = :id")
    suspend fun getById(id: String): QuickNoteEntity?

    @Query("SELECT * FROM quick_notes WHERE id = :id AND deleted = 0")
    fun observeReminderTarget(id: String): Flow<QuickNoteEntity?>

    /** 插入或替换(以 id 为主键)。 */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: QuickNoteEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMissing(entities: List<QuickNoteEntity>): List<Long>

    @Query(
        "UPDATE quick_notes SET title = :title, content = CASE WHEN encrypted THEN content ELSE :content END, " +
            "encrypted_content = CASE WHEN encrypted THEN encrypted_content ELSE '' END, " +
            "tags = :tags, content_type = :contentType, updated_at = :now " +
            "WHERE id = :id AND deleted = 0 AND encrypted = :encrypted AND (:encrypted = 0 OR :content = '')",
    )
    suspend fun updateActiveContent(
        id: String,
        title: String,
        content: String,
        tags: String,
        contentType: String,
        encrypted: Boolean,
        now: Long,
    ): Int

    @Transaction
    suspend fun editIfUnchanged(
        original: QuickNoteEntity,
        title: String,
        content: String,
        tags: List<String>,
        contentType: String,
    ): Boolean {
        val latest = getById(original.id) ?: return false
        if (latest.deleted || latest.encrypted != original.encrypted || latest.encryptedContent != original.encryptedContent ||
            latest.title != original.title || latest.content != original.content || latest.tags != original.tags ||
            latest.contentType != original.contentType
        ) {
            return false
        }
        return updateActiveContent(
            original.id, title, content, QuickNoteConverters().fromStringList(tags), contentType,
            original.encrypted, System.currentTimeMillis(),
        ) == 1
    }

    @Query("UPDATE quick_notes SET attachments_json = :paths, updated_at = :now WHERE id = :id AND deleted = 0")
    suspend fun updateAttachments(id: String, paths: String, now: Long): Int

    @Transaction
    suspend fun changeAttachment(id: String, path: String, add: Boolean): Boolean {
        val note = getById(id)?.takeUnless { it.deleted } ?: return false
        val paths = decodeNoteAttachments(note.attachmentsJson).toMutableList()
        if (add) {
            if (path in paths) return true
            paths.add(path)
        } else if (!paths.removeAll { it == path }) return false
        return updateAttachments(id, encodeNoteAttachments(paths), System.currentTimeMillis()) == 1
    }

    /** P0-10: 备份导出用 — 全量读取(含回收站)。 */
    @Query("SELECT * FROM quick_notes")
    suspend fun getAll(): List<QuickNoteEntity>

    /** P0-10: 备份恢复用 — 全量清空。 */
    @Query("DELETE FROM quick_notes")
    suspend fun deleteAll()

    /** 移入回收站(soft delete)。 */
    @Query("UPDATE quick_notes SET deleted = 1, reminder_at = 0, deleted_at = :now, updated_at = :now WHERE id = :id AND deleted = 0")
    suspend fun moveToTrash(id: String, now: Long = System.currentTimeMillis()): Int

    /** 从回收站恢复。 */
    @Query("UPDATE quick_notes SET deleted = 0, reminder_at = 0, deleted_at = 0, updated_at = :now WHERE id = :id AND deleted = 1")
    suspend fun restore(id: String, now: Long = System.currentTimeMillis()): Int

    /** 永久删除单条记录。 */
    @Query("DELETE FROM quick_notes WHERE id = :id AND deleted = 1 AND deleted_at = :deletedAt")
    suspend fun deleteTrashVersion(id: String, deletedAt: Long): Int

    @Transaction
    suspend fun deleteConfirmedTrash(confirmed: List<QuickNoteEntity>): List<QuickNoteEntity> = buildList {
        for (entry in confirmed) {
            val latest = getById(entry.id)
            if (latest != null && deleteTrashVersion(entry.id, entry.deletedAt) == 1) add(latest)
        }
    }

    /** 清理回收站中早于 [before] 的记录(定时清理用)。 */
    @Query("DELETE FROM quick_notes WHERE deleted = 1 AND deleted_at < :before")
    suspend fun cleanOldTrash(before: Long)

    /** 切换置顶状态。 */
    @Query("UPDATE quick_notes SET pinned = :pinned, updated_at = :now WHERE id = :id AND deleted = 0")
    suspend fun setPinned(id: String, pinned: Boolean, now: Long = System.currentTimeMillis()): Int

    /**
     * v1.0.18: 设置文件夹。
     * folder 传空串表示移出文件夹(未分类)。
     */
    @Query("UPDATE quick_notes SET folder = :folder, updated_at = :now WHERE id = :id AND deleted = 0")
    suspend fun setFolder(id: String, folder: String, now: Long = System.currentTimeMillis())

    /**
     * v1.0.18: 设置内容类型(plain / markdown)。
     */
    @Query("UPDATE quick_notes SET content_type = :contentType, updated_at = :now WHERE id = :id AND deleted = 0")
    suspend fun setContentType(id: String, contentType: String, now: Long = System.currentTimeMillis())

    // 提醒账本的同步临界区只在 IO 线程调用，避免挂起后丢失互斥。
    @Query("SELECT * FROM quick_notes WHERE id = :id AND deleted = 0")
    fun activeReminderNote(id: String): QuickNoteEntity?

    @Query("UPDATE quick_notes SET reminder_at = :at WHERE id = :id AND deleted = 0 AND reminder_at = :expected")
    fun replaceReminder(id: String, expected: Long, at: Long): Int

    @Query("SELECT id, reminder_at FROM quick_notes WHERE deleted = 0 AND reminder_at > 0")
    fun pendingNoteReminders(): List<NoteReminderTime>

    @Query(
        """
        UPDATE quick_notes SET encrypted = :encrypt,
            encrypted_content = CASE WHEN :encrypt THEN :result ELSE '' END,
            content = CASE WHEN :encrypt THEN '' ELSE :result END, updated_at = :now
        WHERE id = :id AND deleted = 0 AND encrypted != :encrypt
            AND content = :oldPlain AND encrypted_content = :oldCipher
    """,
    )
    fun changeEncryption(id: String, encrypt: Boolean, oldPlain: String, oldCipher: String, result: String, now: Long): Int
}

data class NoteReminderTime(val id: String, @androidx.room.ColumnInfo(name = "reminder_at") val at: Long)

private fun QuickNoteEntity.searchScore(keyword: String): Int {
    val normalized = title.lowercase()
    var score = when {
        normalized == keyword -> 100
        normalized.startsWith(keyword) -> 60
        normalized.contains(keyword) -> 30
        else -> 0
    }
    if (!encrypted && content.lowercase().contains(keyword)) score += 10
    if (tags.any { it.lowercase().contains(keyword) }) score += 15
    return if (score > 0 && pinned) score + 50 else score
}
