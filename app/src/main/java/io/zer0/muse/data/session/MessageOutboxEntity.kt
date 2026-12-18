package io.zer0.muse.data.session

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import io.zer0.ai.core.AttachmentRef
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlin.uuid.Uuid

/**
 * 消息发送 outbox 实体(持久化发送队列)。
 *
 * 解决"用户刚点击发送就退出 App,进程被系统杀死导致消息丢失"的问题:
 * 消费前写入，首个生成检查点接管后删除。重新打开目标会话时恢复。
 */
@Entity(
    tableName = "message_outbox",
    foreignKeys = [
        ForeignKey(
            entity = SessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index("sessionId"),
        Index("createdAt"),
    ],
)
@kotlinx.serialization.Serializable
data class MessageOutboxEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val text: String,
    @ColumnInfo(defaultValue = "[]") val imageBase64Json: String = "[]",
    val userMessageId: String,
    val assistantMessageId: String,
    val createdAt: Long,
    @ColumnInfo(defaultValue = "NULL") val replyToMessageId: String? = null,
    @ColumnInfo(defaultValue = "NULL") val payloadJson: String? = null,
    // A position exists only while the message is still in the composer's queue.
    @ColumnInfo(defaultValue = "NULL") val queueOrder: Long? = null,
)

@Serializable
private data class OutboxAttachmentRefs(
    val attachments: List<AttachmentRef> = emptyList(),
    val parentMessageId: String? = null,
)

/** Recreates the accepted user turn when deleting only its pending reply. */
internal fun MessageOutboxEntity.readUserMessage(): UIMessage {
    val payload = payloadJson?.let { AppJson.decodeFromString<OutboxAttachmentRefs>(it) }
    return UIMessage(
        id = Uuid.parse(userMessageId),
        role = MessageRole.USER,
        content = text,
        imageBase64List = AppJson.decodeFromString<List<String>>(imageBase64Json),
        attachments = payload?.attachments.orEmpty(),
        createdAt = createdAt,
        replyToMessageId = replyToMessageId,
        parentMessageId = payload?.parentMessageId,
    )
}

internal fun MessageOutboxEntity.withoutQueuedQuote(): MessageOutboxEntity {
    require(queueOrder != null)
    // Edit the stored object in place to preserve fields added by other versions.
    val updated = payloadJson?.let { raw ->
        val payload = try {
            AppJson.parseToJsonElement(raw) as? JsonObject ?: return@let raw
        } catch (error: IllegalArgumentException) {
            io.zer0.common.Logger.w("Outbox", "Keeping unreadable queued draft while clearing the source link")
            return@let raw
        }
        val composer = payload["composer"] as? JsonObject ?: return@let raw
        JsonObject(payload + ("composer" to JsonObject(composer - "reply"))).toString()
    }
    return copy(replyToMessageId = null, payloadJson = updated)
}

internal fun editedQuestionOutboxId(questionId: String): String = "edit/$questionId"

@Dao
interface MessageOutboxDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: MessageOutboxEntity)

    @Query("DELETE FROM message_outbox WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("SELECT * FROM message_outbox WHERE id = :id")
    suspend fun getById(id: String): MessageOutboxEntity?

    @Query("SELECT * FROM message_outbox ORDER BY createdAt ASC")
    suspend fun getAll(): List<MessageOutboxEntity>

    @Query("SELECT * FROM message_outbox WHERE queueOrder IS NULL AND id NOT LIKE 'edit/%' ORDER BY createdAt ASC, rowid ASC")
    suspend fun getSubmitted(): List<MessageOutboxEntity>

    @Query(
        "SELECT * FROM message_outbox WHERE sessionId = :sessionId AND queueOrder IS NULL AND id NOT LIKE 'edit/%' ORDER BY createdAt ASC, rowid ASC",
    )
    suspend fun getBySessionId(sessionId: String): List<MessageOutboxEntity>

    @Query(
        "SELECT o.* FROM message_outbox o " +
            "JOIN messages q ON q.id = o.userMessageId AND q.sessionId = o.sessionId AND q.deletedAt IS NULL " +
            "JOIN messages a ON a.id = o.assistantMessageId AND a.sessionId = o.sessionId AND a.deletedAt IS NULL " +
            "WHERE o.sessionId = :sessionId AND o.id LIKE 'edit/%' ORDER BY o.createdAt DESC, o.rowid DESC LIMIT 1",
    )
    suspend fun getLatestEditedQuestion(sessionId: String): MessageOutboxEntity?

    @Query("DELETE FROM message_outbox WHERE sessionId = :sessionId AND id = :id")
    suspend fun deleteEditedQuestion(sessionId: String, id: String)

    @Query("SELECT * FROM message_outbox WHERE sessionId = :sessionId AND queueOrder IS NOT NULL ORDER BY queueOrder ASC, rowid ASC")
    suspend fun getQueued(sessionId: String): List<MessageOutboxEntity>

    @Query("DELETE FROM message_outbox WHERE sessionId = :sessionId AND queueOrder IS NOT NULL AND id IN (:ids)")
    suspend fun deleteQueued(sessionId: String, ids: List<String>): Int

    @Query("SELECT COUNT(*) FROM message_outbox")
    suspend fun count(): Int

    /** 软删除会话时同步清理残留发送任务，阻止启动恢复再次写入。 */
    @Query("DELETE FROM message_outbox WHERE sessionId = :sessionId")
    suspend fun deleteBySession(sessionId: String)

    /** P0-10: 备份恢复用 — 全量清空。 */
    @Query("DELETE FROM message_outbox")
    suspend fun deleteAll()
}
