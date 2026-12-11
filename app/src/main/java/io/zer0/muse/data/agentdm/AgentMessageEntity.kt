package io.zer0.muse.data.agentdm

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import io.zer0.muse.data.session.MuseDb
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

internal const val LOCAL_USER_INBOX_RECIPIENT = "recipient:local-user"

/**
 * Agent 间私信系统。
 *
 * Agent 间异步私信,Room 持久化。
 * 支持频道模式回复 (在群聊中以频道消息形式回复)。
 */
@Serializable
@Entity(
    tableName = "agent_messages",
    indices = [
        Index(value = ["taskId"]),
        Index(value = ["localUserDelivery", "to_agent_id", "created_at", "id"]),
        Index(value = ["localUserDelivery", "to_agent_id", "from_agent_id", "created_at", "id"]),
        Index(value = ["requestId"], unique = true),
    ],
)
data class AgentMessageEntity(
    @PrimaryKey
    val id: String,
    /** 发送方 agent id */
    @ColumnInfo(name = "from_agent_id")
    val fromAgentId: String,
    /** 接收方 agent id */
    @ColumnInfo(name = "to_agent_id")
    val toAgentId: String,
    /** 消息内容 */
    val content: String,
    /** 是否已读 */
    @ColumnInfo(name = "is_read", defaultValue = "0")
    val isRead: Boolean = false,
    /** 回复的原始消息 id (用于线程) */
    @ColumnInfo(name = "reply_to_id")
    val replyToId: String? = null,
    /** 创建时间戳 */
    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),
    /** 关联的 Agent 任务 id；非任务私信为空。 */
    @ColumnInfo(defaultValue = "") val taskId: String = "",
    /** 发送幂等键；同一键只落一条。普通私信为 null。 */
    @ColumnInfo(defaultValue = "NULL") val requestId: String? = null,
    @ColumnInfo(defaultValue = "") val originSessionId: String = "",
    @ColumnInfo(defaultValue = "") val sourceMessageId: String = "",
    @ColumnInfo(defaultValue = "") val senderName: String = "",
    @ColumnInfo(defaultValue = "") val scheduledExecutionId: String = "",
    @ColumnInfo(defaultValue = "0") val localUserDelivery: Boolean = false,
)

data class UserInboxSender(
    val fromAgentId: String,
    val senderName: String,
)

@Dao
interface AgentMessageDao {
    @Query("SELECT * FROM agent_messages WHERE localUserDelivery = 0 ORDER BY created_at DESC, id DESC LIMIT :limit")
    fun observeInboxRows(limit: Int): Flow<List<AgentMessageEntity>>

    @Query("SELECT COUNT(*) FROM agent_messages WHERE is_read = 0 AND localUserDelivery = 0")
    fun observeInboxUnreadCount(): Flow<Int>

    @Query("UPDATE agent_messages SET is_read = 1 WHERE is_read = 0 AND localUserDelivery = 0")
    suspend fun markInboxRead()

    @Query(
        "SELECT parentTaskId FROM subagent_threads WHERE assistantId = :assistantId " +
            "AND (lastRequestId = :requestId OR parentRequestId = :requestId) AND parentTaskId != '' " +
            "UNION SELECT parentTaskId FROM bot_task_runs WHERE delegationRequestId = :requestId AND parentTaskId != '' LIMIT 2",
    )
    suspend fun findDelegationParentIds(requestId: String, assistantId: String): List<String>

    @Query(
        """SELECT * FROM agent_messages WHERE localUserDelivery = 1 AND to_agent_id = 'recipient:local-user'
           AND (:senderId IS NULL OR from_agent_id = :senderId) AND (:unreadOnly = 0 OR is_read = 0)
           ORDER BY created_at DESC, id DESC LIMIT :limit""",
    )
    fun observeUserInbox(senderId: String?, unreadOnly: Boolean, limit: Int): Flow<List<AgentMessageEntity>>

    @Query(
        """SELECT m.from_agent_id AS fromAgentId, m.senderName FROM agent_messages m
           WHERE m.localUserDelivery = 1 AND m.to_agent_id = 'recipient:local-user' AND NOT EXISTS (
              SELECT 1 FROM agent_messages latest
              WHERE latest.localUserDelivery = 1 AND latest.to_agent_id = m.to_agent_id AND latest.from_agent_id = m.from_agent_id
                AND (latest.created_at > m.created_at OR (latest.created_at = m.created_at AND latest.id > m.id))
           )
           ORDER BY m.created_at DESC, m.id DESC""",
    )
    fun observeUserInboxSenders(): Flow<List<UserInboxSender>>

    @Query("SELECT * FROM agent_messages WHERE localUserDelivery = 1 AND to_agent_id = 'recipient:local-user' AND id = :id")
    fun observeUserInboxMessage(id: String): Flow<AgentMessageEntity?>

    @Query("UPDATE agent_messages SET is_read = 1 WHERE localUserDelivery = 1 AND to_agent_id = 'recipient:local-user' AND id = :id")
    suspend fun markUserInboxMessageRead(id: String)

    @Query("SELECT * FROM agent_messages WHERE localUserDelivery = 0 AND to_agent_id = :agentId ORDER BY created_at DESC LIMIT :limit")
    suspend fun getInbox(agentId: String, limit: Int = 50): List<AgentMessageEntity>

    @Query("SELECT * FROM agent_messages WHERE localUserDelivery = 0 AND from_agent_id = :agentId ORDER BY created_at DESC LIMIT :limit")
    suspend fun getSent(agentId: String, limit: Int = 50): List<AgentMessageEntity>

    @Query(
        "SELECT * FROM agent_messages WHERE localUserDelivery = 0 AND ((from_agent_id = :a AND to_agent_id = :b) OR (from_agent_id = :b AND to_agent_id = :a)) ORDER BY created_at ASC LIMIT :limit",
    )
    suspend fun getConversation(a: String, b: String, limit: Int = 100): List<AgentMessageEntity>

    @Query("SELECT COUNT(*) FROM agent_messages WHERE localUserDelivery = 0 AND to_agent_id = :agentId AND is_read = 0")
    suspend fun getUnreadCount(agentId: String): Int

    @Query("UPDATE agent_messages SET is_read = 1 WHERE localUserDelivery = 0 AND id = :id")
    suspend fun markRead(id: String): Int

    @Query("UPDATE agent_messages SET is_read = 1 WHERE localUserDelivery = 0 AND to_agent_id = :agentId")
    suspend fun markAllRead(agentId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: AgentMessageEntity)

    /** 幂等发送：唯一键冲突时保留已有行，返回值 0 表示命中已有消息。 */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(entity: AgentMessageEntity): Long

    @Query("SELECT * FROM agent_messages WHERE requestId = :requestId LIMIT 1")
    suspend fun getByRequestId(requestId: String): AgentMessageEntity?

    @Query("DELETE FROM agent_messages WHERE created_at < :before AND localUserDelivery = 0")
    suspend fun deleteOlderThan(before: Long)

    @Query("SELECT * FROM agent_messages WHERE localUserDelivery = 0 AND to_agent_id = :agentId AND is_read = 0 ORDER BY created_at DESC")
    fun observeUnread(agentId: String): Flow<List<AgentMessageEntity>>

    @Query("SELECT * FROM agent_messages")
    suspend fun getAll(): List<AgentMessageEntity>

    @Query("DELETE FROM agent_messages")
    suspend fun deleteAll()
}

internal suspend fun MuseDb.recordLocalUserDelivery(
    assistantId: String,
    originSessionId: String,
    messageId: String,
    content: String,
    createdAt: Long,
    taskId: String = "",
    senderName: String = "",
    scheduledExecutionId: String = "",
) {
    val origin = sessionDao().getById(originSessionId) ?: return
    if (origin.assistantId != assistantId || origin.deletedAt != null || origin.externalA2aSession || origin.isMiniPhone) return
    agentMessageDao().insertIgnore(
        AgentMessageEntity(
            id = "local-user:$messageId",
            fromAgentId = assistantId,
            toAgentId = LOCAL_USER_INBOX_RECIPIENT,
            content = content,
            createdAt = createdAt,
            taskId = taskId,
            originSessionId = originSessionId,
            sourceMessageId = messageId,
            senderName = senderName.ifBlank { assistantDao().getById(assistantId)?.name.orEmpty() },
            scheduledExecutionId = scheduledExecutionId,
            localUserDelivery = true,
        ),
    )
}
