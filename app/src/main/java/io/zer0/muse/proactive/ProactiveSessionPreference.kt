package io.zer0.muse.proactive

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.session.SessionEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable

/**
 * Per-session mute for proactive messages.
 *
 * This is intentionally separate from SessionEntity: muting one conversation
 * must never rewrite the global proactive configuration or another session.
 */
@Entity(
    tableName = "session_proactive_preferences",
    foreignKeys = [
        ForeignKey(
            entity = SessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["sessionId"], unique = true)],
)
@Serializable
data class SessionProactivePreferenceEntity(
    @PrimaryKey val sessionId: String,
    @ColumnInfo(defaultValue = "0") val muted: Boolean = false,
)

@Dao
interface SessionProactivePreferenceDao {
    @Upsert
    suspend fun upsert(preference: SessionProactivePreferenceEntity)

    @Query("SELECT muted FROM session_proactive_preferences WHERE sessionId = :sessionId LIMIT 1")
    suspend fun muted(sessionId: String): Boolean?

    @Query("SELECT muted FROM session_proactive_preferences WHERE sessionId = :sessionId LIMIT 1")
    fun observeMuted(sessionId: String): Flow<Boolean?>

    @Query(
        "SELECT COALESCE(p.muted, 0) FROM sessions AS s " +
            "LEFT JOIN session_proactive_preferences AS p ON p.sessionId = s.id " +
            "WHERE s.id = :sessionId AND s.deletedAt IS NULL AND s.archived = 0 " +
            "AND s.external_a2a_session = 0 AND s.isMiniPhone = 0",
    )
    suspend fun publicationMute(sessionId: String): Boolean?

    @Query(
        "SELECT EXISTS(SELECT 1 FROM sessions WHERE id = :sessionId AND deletedAt IS NULL AND archived = 0 " +
            "AND external_a2a_session = 0 AND isMiniPhone = 0)",
    )
    suspend fun isActiveLocalSession(sessionId: String): Boolean

    @Transaction
    suspend fun saveMute(sessionId: String, value: Boolean, generation: Long): Boolean {
        if (ProcessWriteGate.restoring || generation != ProcessWriteGate.generation || !isActiveLocalSession(sessionId)) return false
        if (value) {
            upsert(SessionProactivePreferenceEntity(sessionId = sessionId, muted = true))
            retirePendingNotifications(sessionId)
        } else {
            delete(sessionId)
        }
        val saved = (muted(sessionId) == true) == value
        check(!ProcessWriteGate.restoring && generation == ProcessWriteGate.generation)
        return saved
    }

    @Query(
        "UPDATE proactive_outcome SET notificationState = 'NONE', notificationError = NULL, " +
            "notificationNextAttemptAt = 0 WHERE sessionId = :sessionId AND notificationState IN ('PENDING', 'FAILED')",
    )
    suspend fun retirePendingNotifications(sessionId: String)

    @Query("SELECT sessionId FROM session_proactive_preferences WHERE muted = 1")
    suspend fun mutedSessionIds(): List<String>

    @Query("DELETE FROM session_proactive_preferences WHERE sessionId = :sessionId")
    suspend fun delete(sessionId: String)

    @Query("SELECT * FROM session_proactive_preferences")
    suspend fun getAll(): List<SessionProactivePreferenceEntity>

    @Query("DELETE FROM session_proactive_preferences")
    suspend fun deleteAll()
}

class ProactiveSessionPreferenceRepository(
    private val dao: SessionProactivePreferenceDao,
) {
    suspend fun isMuted(sessionId: String): Boolean = dao.muted(sessionId) == true

    internal suspend fun publicationMute(sessionId: String): Boolean? = dao.publicationMute(sessionId)

    fun observeMuted(sessionId: String): Flow<Boolean> = dao.observeMuted(sessionId).map { it == true }

    suspend fun setMuted(sessionId: String, muted: Boolean, generation: Long = ProcessWriteGate.generation): Boolean =
        dao.saveMute(sessionId, muted, generation)

    suspend fun mutedSessionIds(): Set<String> = dao.mutedSessionIds().toSet()
}
