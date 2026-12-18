package io.zer0.muse.data.assistant

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import io.zer0.common.AppJson
import io.zer0.common.Logger
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException

@Serializable
data class AssistantRoleProfile(
    val name: String,
    val summary: String,
    val avatarEmoji: String,
    val personaDefinition: String,
    val systemPrompt: String,
    val thinkingChain: String,
    val messageTemplate: String,
    val presetMessagesJson: String,
    val voiceSettingsJson: String = "",
) {
    fun applyTo(assistant: AssistantEntity): AssistantEntity = assistant.copy(
        name = name,
        summary = summary,
        avatarEmoji = avatarEmoji,
        personaDefinition = personaDefinition,
        systemPrompt = systemPrompt,
        thinkingChain = thinkingChain,
        messageTemplate = messageTemplate,
        presetMessagesJson = presetMessagesJson,
        roleVoiceSettingsJson = voiceSettingsJson,
    )

    fun spokenInstructions(): String = listOf(name, summary, personaDefinition, systemPrompt)
        .map(String::trim).filter(String::isNotEmpty).distinct().joinToString("\n\n")
}

fun AssistantEntity.roleProfile() = AssistantRoleProfile(
    name = name,
    summary = summary,
    avatarEmoji = avatarEmoji,
    personaDefinition = personaDefinition,
    systemPrompt = systemPrompt,
    thinkingChain = thinkingChain,
    messageTemplate = messageTemplate,
    presetMessagesJson = presetMessagesJson,
    voiceSettingsJson = roleVoiceSettingsJson,
)

@Serializable
data class AssistantRoleVoiceSettings(
    val speech: AssistantRoleSpeechVoice? = null,
    val live: String = "",
)

@Serializable
data class AssistantRoleSpeechVoice(val engine: String, val voiceId: String, val name: String = "") {
    val valid: Boolean get() = (engine == "elevenlabs" || engine == "fish") && voiceId.isNotBlank()
}

fun AssistantEntity.roleVoiceSettings(): AssistantRoleVoiceSettings {
    if (roleVoiceSettingsJson.isBlank()) return AssistantRoleVoiceSettings()
    return try {
        AppJson.decodeFromString<AssistantRoleVoiceSettings>(roleVoiceSettingsJson)
    } catch (error: SerializationException) {
        Logger.w("AssistantRole", "Unreadable voice settings", error)
        AssistantRoleVoiceSettings()
    }
}

fun AssistantEntity.withRoleVoiceSettings(value: AssistantRoleVoiceSettings): AssistantEntity = copy(
    roleVoiceSettingsJson = if (value == AssistantRoleVoiceSettings()) "" else AppJson.encodeToString(value),
)

@Entity(
    tableName = "assistant_role_revisions",
    foreignKeys = [
        ForeignKey(
            entity = AssistantEntity::class,
            parentColumns = ["id"],
            childColumns = ["assistantId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["assistantId", "id"])],
)
@Serializable
data class AssistantRoleRevision(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val assistantId: String,
    val replacedAt: Long,
    val profileJson: String,
)

@Dao
interface AssistantRoleRevisionDao {
    @Query("SELECT MAX(id) FROM assistant_role_revisions WHERE assistantId = :assistantId")
    suspend fun latestId(assistantId: String): Long?

    @Query("SELECT * FROM assistant_role_revisions WHERE assistantId = :assistantId ORDER BY id DESC")
    fun observe(assistantId: String): Flow<List<AssistantRoleRevision>>

    @Query("SELECT profileJson FROM assistant_role_revisions WHERE assistantId = :assistantId")
    suspend fun profilesFor(assistantId: String): List<String>

    @Query("SELECT * FROM assistant_role_revisions WHERE assistantId = :assistantId AND id = :revisionId")
    suspend fun get(assistantId: String, revisionId: Long): AssistantRoleRevision?

    @Insert
    suspend fun insert(revision: AssistantRoleRevision)

    @Insert
    suspend fun insertAll(revisions: List<AssistantRoleRevision>)

    @Query("SELECT * FROM assistant_role_revisions ORDER BY id ASC")
    suspend fun getAll(): List<AssistantRoleRevision>

    @Query("SELECT COUNT(*) FROM assistant_role_revisions")
    suspend fun count(): Int

    @Query(
        """DELETE FROM assistant_role_revisions WHERE assistantId = :assistantId AND id NOT IN (
            SELECT id FROM assistant_role_revisions WHERE assistantId = :assistantId ORDER BY id DESC LIMIT :limit
        )""",
    )
    suspend fun trim(assistantId: String, limit: Int)
}
