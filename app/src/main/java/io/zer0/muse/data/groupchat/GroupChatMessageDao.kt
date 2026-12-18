package io.zer0.muse.data.groupchat

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import io.zer0.muse.data.session.ImageReferenceRow
import io.zer0.muse.data.session.collectImageReferences
import kotlinx.coroutines.flow.Flow

/**
 * 群聊消息计数投影(按 chatId 分组,用于 Top N 活跃群聊)。
 */
data class GroupChatMessageCount(
    val chatId: String,
    val cnt: Int,
)

data class PublicGroupMessageMatch(
    val id: String,
    val chatId: String,
    val groupName: String,
    val senderName: String,
    val senderType: String,
    val messageType: String,
    val body: String,
    val timestamp: Long,
)

/**
 * 群聊消息数据访问对象。
 *
 * 负责消息实体的 CRUD + Flow 观察,以及按 chatId 分组统计(Top N 活跃群聊)。
 */
@Dao
interface GroupChatMessageDao {

    /**
     * 观察指定群聊的消息(按 timestamp 升序,聊天界面用)。
     * M4: 暂用 LIMIT 200 上限,后续可改 PagingSource。
     * M8: 用 id 作为次级排序 key,避免同毫秒碰撞。
     *
     * v1.53-GC: 全量观察长群聊有 OOM 风险(图片 base64 直存 DB),新代码改用
     * [observeRecentMessages] + [getOlderMessages] 分页加载。本方法保留向后兼容,
     * 已在 Repository 层标注 @Deprecated。
     */
    @Query("SELECT * FROM group_chat_messages WHERE chatId = :chatId ORDER BY timestamp ASC, id ASC LIMIT 200")
    fun observeMessages(chatId: String): Flow<List<GroupChatMessageEntity>>

    /**
     * v1.53-GC: 观察指定群聊最近 limit 条消息(按 timestamp 升序),分页首屏 Flow 实时更新用。
     *
     * 子查询先按 DESC 取最近 limit 条,外层再按 ASC 排序,保证返回「最近 limit 条」且按时间正序。
     * 用于替代全量 [observeMessages]:聊天界面首屏只观察最近一页,新消息到达时 Flow 自动重发,
     * ViewModel 据此增量追加到已加载列表。M8: 用 id 作次级排序 key,避免同毫秒碰撞。
     */
    @Query(
        "SELECT * FROM (SELECT * FROM group_chat_messages WHERE chatId = :chatId ORDER BY timestamp DESC, id DESC LIMIT :limit) ORDER BY timestamp ASC, id ASC",
    )
    fun observeRecentMessages(chatId: String, limit: Int): Flow<List<GroupChatMessageEntity>>

    /**
     * v1.53-GC: 窗口加载 — 取早于锚点(timestamp, id)的前 limit 条消息(降序)。
     *
     * 用于上滑加载更多:以当前列表最早一条消息的 (timestamp, id) 为双锚点,取更早的历史。
     * 双锚点(timestamp + id)避免同毫秒消息被漏取或重复。返回顺序为降序(最新在前),
     * 调用方(Repository)需自行 reversed() 转为升序后前置拼接。
     */
    @Query(
        "SELECT * FROM group_chat_messages WHERE chatId = :chatId AND (timestamp < :beforeTimestamp OR (timestamp = :beforeTimestamp AND id < :beforeId)) ORDER BY timestamp DESC, id DESC LIMIT :limit",
    )
    suspend fun getOlderMessages(chatId: String, beforeTimestamp: Long, beforeId: String, limit: Int): List<GroupChatMessageEntity>

    @Query(
        "SELECT * FROM group_chat_messages WHERE chatId = :chatId AND (timestamp > :afterTimestamp OR (timestamp = :afterTimestamp AND id > :afterId)) ORDER BY timestamp ASC, id ASC LIMIT :limit",
    )
    suspend fun getNewerMessages(chatId: String, afterTimestamp: Long, afterId: String, limit: Int): List<GroupChatMessageEntity>

    /** 插入或更新消息(冲突时替换)。 */
    @Upsert
    suspend fun upsert(message: GroupChatMessageEntity)

    /** 批量插入消息。 */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(messages: List<GroupChatMessageEntity>)

    /** 按 id 删除单条消息。 */
    @Query("DELETE FROM group_chat_messages WHERE id = :id")
    suspend fun deleteById(id: String)

    // ── 审计修复 (5.3): 删除后重算冗余字段用的查询 ──

    /** 按 id 取单条消息。 */
    @Query("SELECT * FROM group_chat_messages WHERE id = :id")
    suspend fun getById(id: String): GroupChatMessageEntity?

    @Query("SELECT * FROM group_chat_messages WHERE chatId = :chatId AND id = :id")
    suspend fun getInGroup(chatId: String, id: String): GroupChatMessageEntity?

    @Query(
        "SELECT id, senderId, SUBSTR(body, 1, 8000) AS body, timestamp FROM group_chat_messages " +
            "WHERE chatId = :chatId AND id = :id AND senderType = 'assistant' AND messageType = 'normal' " +
            "AND whisper_target_id IS NULL",
    )
    suspend fun getRevisionSource(chatId: String, id: String): GroupChatRevisionSource?

    @Query(
        "SELECT senderName, SUBSTR(body, 1, 2000) AS body, senderType, messageType FROM group_chat_messages " +
            "WHERE chatId = :chatId AND whisper_target_id IS NULL " +
            "AND messageType != '$GROUP_MISSING_REPLY' " +
            "AND (timestamp < :timestamp OR (timestamp = :timestamp AND id < :id)) " +
            "ORDER BY timestamp DESC, id DESC LIMIT :limit",
    )
    suspend fun getRevisionHistory(chatId: String, timestamp: Long, id: String, limit: Int): List<GroupChatRevisionLine>

    @Query("SELECT chatId FROM group_chat_messages WHERE id = :id")
    suspend fun getChatIdForMessage(id: String): String?

    @Query(
        "SELECT id, chatId, fileAttachmentsJson, senderType, senderId, whisper_target_id AS whisperTargetId FROM group_chat_messages WHERE id IN (:ids)",
    )
    suspend fun getDeletionEntries(ids: List<String>): List<GroupMessageDeletionEntry>

    @Query(
        "SELECT id, chatId, fileAttachmentsJson, senderType, senderId, whisper_target_id AS whisperTargetId FROM group_chat_messages WHERE chatId = :chatId",
    )
    suspend fun getDeletionEntriesInGroup(chatId: String): List<GroupMessageDeletionEntry>

    @Query(
        "SELECT senderType, body FROM group_chat_messages WHERE chatId = :chatId AND messageType != '$GROUP_MISSING_REPLY' AND " +
            "((senderType = 'user' AND whisper_target_id = :memberId) OR " +
            "(senderType = 'assistant' AND senderId = :memberId AND whisper_target_id = 'local_user')) " +
            "ORDER BY timestamp ASC, rowid ASC",
    )
    suspend fun whisperHistory(chatId: String, memberId: String): List<GroupWhisperLine>

    @Query("DELETE FROM group_chat_messages WHERE chatId = :chatId AND id IN (:ids)")
    suspend fun deleteInGroup(chatId: String, ids: List<String>)

    @Query("DELETE FROM group_chat_messages WHERE chatId = :chatId AND messageType = '$GROUP_MISSING_REPLY' AND reply_to_id IN (:ids)")
    suspend fun deleteMissingRepliesForSources(chatId: String, ids: List<String>)

    @Query(
        "SELECT EXISTS(SELECT 1 FROM group_chat_messages WHERE chatId = :chatId AND messageType = '$GROUP_MISSING_REPLY' " +
            "AND whisper_target_id IS NULL AND reply_to_id = :sourceId AND senderId = :memberId)",
    )
    suspend fun hasMissingDiscussionReply(chatId: String, sourceId: String, memberId: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM group_chat_messages WHERE chatId = :chatId AND instr(fileAttachmentsJson, :storageToken) > 0)")
    suspend fun referencesAttachment(chatId: String, storageToken: String): Boolean

    @Query(
        "SELECT rowid AS position, imageBase64Json, '[]' AS imageUrlsJson FROM group_chat_messages " +
            "WHERE rowid >= :start AND imageBase64Json != '[]' ORDER BY rowid LIMIT 8",
    )
    suspend fun imageReferencePage(start: Long): List<ImageReferenceRow>

    suspend fun getImageFileReferences(): List<String> = collectImageReferences(::imageReferencePage)

    @Query("SELECT imageBase64Json FROM group_chat_messages WHERE id IN (:ids)")
    suspend fun imageReferencesForDeletion(ids: List<String>): List<String>

    @Query(
        "SELECT COUNT(*) FROM group_chat_messages WHERE chatId = :chatId AND id IN (:ids) AND whisper_target_id IS NULL AND messageType != '$GROUP_MISSING_REPLY'",
    )
    suspend fun countPublicMessages(chatId: String, ids: List<String>): Int

    @Query(
        "SELECT * FROM group_chat_messages WHERE chatId = :chatId AND id IN (:ids) AND whisper_target_id IS NULL AND messageType != '$GROUP_MISSING_REPLY'",
    )
    suspend fun getPublicMessages(chatId: String, ids: List<String>): List<GroupChatMessageEntity>

    @Query(
        "SELECT id FROM group_chat_messages WHERE chatId = :chatId AND fileAttachmentsJson != '[]' " +
            "AND instr(replace(fileAttachmentsJson, '\"base64\":\"\"', ''), '\"base64\"') > 0",
    )
    suspend fun getInlineAttachmentMessageIds(chatId: String): List<String>

    @Query(
        "SELECT DISTINCT chatId FROM group_chat_messages WHERE instr(replace(fileAttachmentsJson, '\"base64\":\"\"', ''), '\"base64\"') > 0",
    )
    suspend fun getGroupsWithInlineAttachments(): List<String>

    @Query("UPDATE group_chat_messages SET fileAttachmentsJson = :json WHERE chatId = :chatId AND id = :messageId")
    suspend fun updateAttachments(chatId: String, messageId: String, json: String)

    @Query("SELECT fileAttachmentsJson FROM group_chat_messages WHERE chatId = :chatId AND fileAttachmentsJson != '[]'")
    suspend fun getGroupAttachmentMetadata(chatId: String): List<String>

    @Query(
        "SELECT SUBSTR(body, 1, 50) FROM group_chat_messages WHERE chatId = :chatId AND whisper_target_id IS NULL " +
            "AND messageType != '$GROUP_MISSING_REPLY' " +
            "ORDER BY timestamp DESC, id DESC LIMIT 1",
    )
    suspend fun getLatestPublicBodySnippet(chatId: String): String?

    @Query("SELECT MAX(timestamp) FROM group_chat_messages WHERE chatId = :chatId")
    suspend fun getLastActivityAt(chatId: String): Long?

    /** 某群聊的消息总数。 */
    @Query("SELECT COUNT(*) FROM group_chat_messages WHERE chatId = :chatId")
    suspend fun countByChat(chatId: String): Int

    /** 删除指定群聊的全部消息(群聊删除时级联调用)。 */
    @Query("DELETE FROM group_chat_messages WHERE chatId = :chatId")
    suspend fun deleteByChat(chatId: String)

    /** 取指定群聊的最近 N 条消息(按 timestamp 降序取再反转,供 Agent 工具读取上下文)。M8: 用 id 作次级排序 key。 */
    @Query("SELECT * FROM group_chat_messages WHERE chatId = :chatId ORDER BY timestamp DESC, id DESC LIMIT :limit")
    suspend fun getRecentMessages(chatId: String, limit: Int): List<GroupChatMessageEntity>

    @Query(
        "SELECT * FROM group_chat_messages WHERE chatId = :chatId AND whisper_target_id IS NULL " +
            "AND messageType != '$GROUP_MISSING_REPLY' " +
            "ORDER BY timestamp DESC, id DESC LIMIT :limit",
    )
    suspend fun getRecentPublicMessages(chatId: String, limit: Int): List<GroupChatMessageEntity>

    @Query(
        "SELECT EXISTS(SELECT 1 FROM group_chat_messages " +
            "WHERE chatId = :chatId AND senderType = 'assistant' AND senderId = :speakerId " +
            "AND messageType = 'normal' AND whisper_target_id IS NULL AND reply_to_id IS NULL AND timestamp >= :since)",
    )
    suspend fun hasLegacyDiscussionReply(chatId: String, speakerId: String, since: Long): Boolean

    /** v1.0.72: 群聊内搜索消息(关键词 LIKE 匹配正文,按时间倒序)。 */
    @Query(
        "SELECT * FROM group_chat_messages WHERE chatId = :chatId AND messageType != '$GROUP_MISSING_REPLY' AND instr(lower(body), lower(:query)) > 0 " +
            "ORDER BY timestamp DESC, id DESC LIMIT :limit",
    )
    suspend fun searchMessages(chatId: String, query: String, limit: Int = 100): List<GroupChatMessageEntity>

    @Query(
        """
        SELECT m.id, m.chatId, g.name AS groupName, m.senderName, m.senderType, m.messageType,
               SUBSTR(m.body, 1, 32768) AS body, m.timestamp
        FROM group_chat_messages m JOIN group_chats g ON g.id = m.chatId
        WHERE g.isArchived = 0 AND m.whisper_target_id IS NULL
            AND m.messageType != '$GROUP_MISSING_REPLY'
            AND (instr(lower(m.body), lower(:query)) > 0 OR instr(lower(m.senderName), lower(:query)) > 0)
        ORDER BY m.timestamp DESC, m.id DESC LIMIT 120
        """,
    )
    fun observePublicSearchMatches(query: String): Flow<List<PublicGroupMessageMatch>>

    @Query(
        """
        SELECT EXISTS(SELECT 1 FROM group_chat_messages m JOIN group_chats g ON g.id = m.chatId
          WHERE m.chatId = :chatId AND m.id = :id AND g.isArchived = 0
            AND m.whisper_target_id IS NULL AND m.messageType != '$GROUP_MISSING_REPLY')
        """,
    )
    suspend fun isPublicSearchResult(chatId: String, id: String): Boolean

    /** 按 chatId 分组统计消息数,取 Top N 活跃群聊(降序)。 */
    @Query("SELECT chatId, COUNT(*) as cnt FROM group_chat_messages GROUP BY chatId ORDER BY cnt DESC LIMIT :limit")
    fun observeTopActiveChats(limit: Int): Flow<List<GroupChatMessageCount>>

    @Query("SELECT * FROM group_chat_messages")
    suspend fun getAll(): List<GroupChatMessageEntity>

    @Query("DELETE FROM group_chat_messages")
    suspend fun deleteAll()
}
