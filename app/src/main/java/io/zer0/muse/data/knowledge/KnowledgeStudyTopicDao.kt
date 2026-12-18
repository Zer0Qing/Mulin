package io.zer0.muse.data.knowledge

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

@Serializable
@Entity(tableName = "knowledge_study_topics", indices = [Index(value = ["kbId", "updatedAt"])])
data class KnowledgeStudyTopicEntity(
    @PrimaryKey val id: String,
    val kbId: String,
    val title: String,
    val sourceIdsJson: String,
    val materialJson: String?,
    val revision: Long,
    val updatedAt: Long,
)

@Dao
interface KnowledgeStudyTopicDao {
    @Insert
    suspend fun insert(topic: KnowledgeStudyTopicEntity)

    @Query("SELECT * FROM knowledge_study_topics WHERE kbId = :kbId ORDER BY updatedAt DESC, id")
    fun observeByKnowledgeBase(kbId: String): Flow<List<KnowledgeStudyTopicEntity>>

    @Query("SELECT * FROM knowledge_study_topics ORDER BY id")
    suspend fun getAll(): List<KnowledgeStudyTopicEntity>

    @Query("SELECT COUNT(*) FROM knowledge_study_topics")
    suspend fun count(): Int

    @Query("SELECT * FROM knowledge_study_topics WHERE id = :id")
    suspend fun get(id: String): KnowledgeStudyTopicEntity?

    @Query(
        "UPDATE knowledge_study_topics SET title = :title, sourceIdsJson = :sourceIdsJson, revision = revision + 1, updatedAt = :now WHERE id = :id AND revision = :expectedRevision",
    )
    suspend fun updateDefinition(id: String, expectedRevision: Long, title: String, sourceIdsJson: String, now: Long): Int

    @Query(
        "UPDATE knowledge_study_topics SET materialJson = :material, revision = revision + 1, updatedAt = :now WHERE id = :id AND revision = :expectedRevision",
    )
    suspend fun updateMaterial(id: String, expectedRevision: Long, material: String, now: Long): Int

    @Query("DELETE FROM knowledge_study_topics WHERE id = :id AND revision = :expectedRevision")
    suspend fun delete(id: String, expectedRevision: Long): Int

    @Query("DELETE FROM knowledge_study_topics WHERE kbId = :kbId")
    suspend fun deleteByKnowledgeBase(kbId: String): Int

    @Query("DELETE FROM knowledge_study_topics")
    suspend fun deleteAll(): Int
}
