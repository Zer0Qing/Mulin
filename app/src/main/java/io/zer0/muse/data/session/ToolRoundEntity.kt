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

/** 持久化的工具轮，保留旧 toolCallInfoJson 作为兼容字段。 */
@kotlinx.serialization.Serializable
@Entity(
    tableName = "tool_rounds",
    foreignKeys = [
        ForeignKey(
            entity = ConversationTurnEntity::class,
            parentColumns = ["turnId"],
            childColumns = ["turnId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["turnId", "roundIndex"], name = "idx_tool_rounds_turn_round"),
        Index(value = ["toolCallId"], name = "idx_tool_rounds_call"),
    ],
)
data class ToolRoundEntity(
    @PrimaryKey val id: String,
    val turnId: String,
    val roundIndex: Int,
    val toolCallId: String,
    val toolName: String,
    val argsJson: String,
    @ColumnInfo(defaultValue = "NULL") val resultJson: String? = null,
    val status: String,
    val startedAt: Long,
    @ColumnInfo(defaultValue = "NULL") val finishedAt: Long? = null,
    @ColumnInfo(defaultValue = "NULL") val errorDetail: String? = null,
)

@Dao
interface ToolRoundDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(round: ToolRoundEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rounds: List<ToolRoundEntity>)

    @Query("SELECT * FROM tool_rounds WHERE turnId = :turnId ORDER BY roundIndex ASC, startedAt ASC")
    suspend fun getByTurn(turnId: String): List<ToolRoundEntity>

    @Query(
        "SELECT EXISTS(SELECT 1 FROM tool_rounds AS r JOIN conversation_turns AS t ON t.turnId = r.turnId " +
            "WHERE t.sessionId = :sessionId AND t.assistantMessageId = :replyId)",
    )
    suspend fun hasRoundsForReply(sessionId: String, replyId: String): Boolean

    @Query(
        "SELECT r.* FROM tool_rounds AS r JOIN conversation_turns AS t ON t.turnId = r.turnId " +
            "WHERE t.sessionId = :sessionId AND t.assistantMessageId = :messageId AND t.phase = 'COMPLETED' " +
            "AND t.finishedAt IS NOT NULL AND r.status = 'SUCCESS' AND r.finishedAt IS NOT NULL " +
            "AND r.toolName = 'knowledge_search' AND r.resultJson IS NOT NULL AND r.errorDetail IS NULL " +
            "AND NOT EXISTS (SELECT 1 FROM conversation_turns AS other " +
            "WHERE other.sessionId = :sessionId AND other.assistantMessageId = :messageId AND other.turnId <> t.turnId)",
    )
    suspend fun getCompletedKnowledgeSearches(sessionId: String, messageId: String): List<ToolRoundEntity>

    @Query("DELETE FROM tool_rounds WHERE turnId = :turnId")
    suspend fun deleteByTurn(turnId: String)

    @Query("DELETE FROM tool_rounds WHERE turnId IN (SELECT turnId FROM conversation_turns WHERE sessionId = :sessionId)")
    suspend fun deleteBySession(sessionId: String)

    /** P0-10: 备份导出用 — 全量读取。 */
    @Query("SELECT * FROM tool_rounds")
    suspend fun getAll(): List<ToolRoundEntity>

    /** P0-10: 备份恢复用 — 全量清空。 */
    @Query("DELETE FROM tool_rounds")
    suspend fun deleteAll()
}
