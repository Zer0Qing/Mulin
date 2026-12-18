package io.zer0.muse.data.groupchat

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * 群聊数据访问对象。
 *
 * 负责群聊实体的 CRUD + Flow 观察,以及跨表的聚合查询
 * (最新消息预览、消息计数),供群聊列表页使用。
 */
@Dao
interface GroupChatDao {

    /** 观察全部群聊(置顶在前,同置顶状态按 updatedAt 降序,排除归档) */
    @Query("SELECT * FROM group_chats WHERE isArchived = 0 ORDER BY pinned DESC, updatedAt DESC")
    fun observeAll(): Flow<List<GroupChatEntity>>

    // 只投影卡片所需字段，旧消息的图片和附件正文不会进入 CursorWindow。
    @Query(
        """
        SELECT g.id, g.name, g.memberIdsJson, g.pinned,
               COALESCE(NULLIF(m.timestamp, 0), g.createdAt) AS activityAt,
               m.senderName AS preview_senderName,
               m.senderType AS preview_senderType,
               m.messageType AS preview_messageType,
               SUBSTR(m.body, 1, 4096) AS preview_body,
               (m.imageBase64Json <> '[]' AND m.imageBase64Json <> '') AS preview_hasImage,
               (m.fileAttachmentsJson <> '[]' AND m.fileAttachmentsJson <> '') AS preview_hasFile,
               CASE WHEN m.id IS NULL THEN NULL ELSE COALESCE(m.videoFileUri <> '', 0) END AS preview_hasVideo
        FROM group_chats AS g
        LEFT JOIN group_chat_messages AS m ON m.id = (
            SELECT id FROM group_chat_messages
            WHERE chatId = g.id AND whisper_target_id IS NULL
            ORDER BY timestamp DESC, id DESC LIMIT 1
        )
        WHERE g.isArchived = :archived
        ORDER BY CASE WHEN :archived THEN 0 ELSE g.pinned END DESC, activityAt DESC, g.id DESC
        """,
    )
    fun observeListEntries(archived: Boolean): Flow<List<GroupChatListEntry>>

    /** 观察单个群聊(用于详情页实时刷新元数据)。 */
    @Query("SELECT * FROM group_chats WHERE id = :id")
    fun observeById(id: String): Flow<GroupChatEntity?>

    /** 按 id 取单个群聊(一次性)。 */
    @Query("SELECT * FROM group_chats WHERE id = :id")
    suspend fun getById(id: String): GroupChatEntity?

    /** 插入或更新群聊(冲突时替换)。 */
    @Upsert
    suspend fun upsert(chat: GroupChatEntity)

    /** 插入新群聊(冲突时忽略)。 */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(chat: GroupChatEntity)

    /** 按 id 删除群聊。 */
    @Query("DELETE FROM group_chats WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("SELECT COUNT(*) FROM group_chat_messages WHERE chatId = :chatId")
    suspend fun countMessages(chatId: String): Int

    @Query(
        "UPDATE group_chats SET lastMessagePreview = :preview, messageCount = messageCount + 1, " +
            "lastActivityAt = :timestamp, updatedAt = :timestamp WHERE id = :id",
    )
    suspend fun recordMessage(id: String, preview: String, timestamp: Long)

    @Query(
        "UPDATE group_chats SET lastMessagePreview = :preview, messageCount = :count, " +
            "lastActivityAt = :timestamp, updatedAt = CASE WHEN :count = 0 THEN createdAt ELSE :timestamp END WHERE id = :id",
    )
    suspend fun refreshMessageMetadata(id: String, preview: String, count: Int, timestamp: Long)

    @Query("UPDATE group_chats SET pinned = :pinned WHERE id = :id")
    suspend fun setPinned(id: String, pinned: Boolean): Int

    @Query("SELECT * FROM group_chats")
    suspend fun getAll(): List<GroupChatEntity>

    @Query("DELETE FROM group_chats")
    suspend fun deleteAll()

    /** v2.x: 更新群聊归档状态 */
    @Query("UPDATE group_chats SET isArchived = :archived WHERE id = :id")
    suspend fun setArchived(id: String, archived: Boolean)
}
