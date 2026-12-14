package io.zer0.muse.data.knowledge

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import io.zer0.muse.rag.SessionAttachment
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

private const val LIBRARY_VISIBILITY = "is_internal = 0 AND file_type != :attachmentType AND id NOT LIKE :attachmentPrefix"
private const val LIBRARY_DOCUMENT_BY_ID = "SELECT * FROM knowledge_docs WHERE id = :id AND $LIBRARY_VISIBILITY"

/**
 * v2.6.x: 文档标题映射用的轻量投影。
 *
 * 检索链路只要 id→title,用 [KnowledgeDocDao.observeAll] 会把 content(整篇正文)一并读进内存,
 * 且该读取在分页循环里每页都会发生一次。
 */
data class KnowledgeDocTitleRow(
    val id: String,
    val title: String,
)

data class StudySourceListRow(val id: String, val title: String)

data class KnowledgeSearchRow(val id: String, val title: String, val excerpt: String)

data class KnowledgeLibraryMatchRow(
    val id: String,
    val title: String,
    val libraryName: String?,
    val filePath: String,
    val metadataJson: String,
    val term: String,
    val excerpt: String,
    val locator: String?,
)

data class KnowledgeBodyIndexRow(
    val sourceKey: String,
    val ordinal: Int,
    val text: String,
    val locator: String?,
    val updatedAt: Long,
    val contentHash: String,
)

data class KnowledgeDocumentPlacement(
    val id: String,
    @ColumnInfo(name = "file_path") val filePath: String,
    @ColumnInfo(name = "metadata_json") val metadataJson: String,
)

data class KnowledgeScopePlacement(
    @ColumnInfo(name = "kb_id") val kbId: String,
    @ColumnInfo(name = "file_path") val filePath: String,
    @ColumnInfo(name = "metadata_json") val metadataJson: String,
)

/**
 * 文档列表用的轻量投影:不读正文,只带字节数与索引状态。
 *
 * [sizeBytes] 由 SQL 现算 `LENGTH(CAST(content AS BLOB))`;把整篇正文读回内存只为量一下
 * 大小,在知识库页第一屏就要卡住。
 */
data class KnowledgeDocListRow(
    val id: String,
    val title: String,
    @ColumnInfo(name = "chunk_count") val chunkCount: Int,
    @ColumnInfo(name = "size_bytes") val sizeBytes: Long,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "embedding_model") val embeddingModel: String,
)

@Dao
interface KnowledgeDocDao {
    /**
     * 列出会话附件候选文档 id(file_type 哨兵或 docId 前缀任一命中)。
     *
     * 启动期孤儿清理只需要 id,用全表 `getAll()` 会把全库正文一并读进内存。
     * 两个条件都查是因为历史数据可能只写了其中一边;漏判会让孤儿附件永远留在检索库里。
     * 前缀由调用方以 LIKE 模式传入([io.zer0.muse.rag.SessionAttachment.DOC_ID_PREFIX] + "%"),
     * 本查询不内嵌业务常量。
     */
    @Query(
        "SELECT id FROM knowledge_docs WHERE file_type = :fileType OR id LIKE :idPrefixPattern",
    )
    suspend fun getAttachmentCandidateIds(fileType: String, idPrefixPattern: String): List<String>

    @Query("SELECT * FROM knowledge_docs ORDER BY updated_at DESC")
    fun observeAll(): Flow<List<KnowledgeDocEntity>>

    /**
     * v2.6.x: id→title 的单次快照(只投影 id/title 两列,不读 content)。
     *
     * 排序与 [observeAll] 一致(updated_at 降序),调用方 `associate` 后得到的映射内容与顺序不变;
     * 语义仍是「取一次」,不返回 Flow、不持续观察。
     */
    @Query("SELECT id, title FROM knowledge_docs ORDER BY updated_at DESC")
    suspend fun getDocTitles(): List<KnowledgeDocTitleRow>

    @Query(
        "SELECT id, title FROM knowledge_docs WHERE id IN (:ids) AND is_internal = 0 " +
            "AND file_type != :attachmentType AND id NOT LIKE :attachmentPrefix",
    )
    suspend fun getVisibleDocumentTitles(
        ids: List<String>,
        attachmentType: String = SessionAttachment.FILE_TYPE,
        attachmentPrefix: String = SessionAttachment.DOC_ID_PREFIX + "%",
    ): List<KnowledgeDocTitleRow>

    @Query(
        "SELECT id, title, SUBSTR(content, 1, 1600) AS excerpt FROM knowledge_docs WHERE id IN (:ids) " +
            "AND is_internal = 0 AND file_type != :attachmentType AND id NOT LIKE :attachmentPrefix",
    )
    suspend fun getVisibleDocumentExcerpts(
        ids: List<String>,
        attachmentType: String = SessionAttachment.FILE_TYPE,
        attachmentPrefix: String = SessionAttachment.DOC_ID_PREFIX + "%",
    ): List<KnowledgeSearchRow>

    /**
     * v1.133: 按知识库 ID 列出文档(默认排除 internal 文档)。
     * kbId 为 "default" 时即用户主库。
     */
    @Query(
        "SELECT * FROM knowledge_docs WHERE kb_id = :kbId AND is_internal = 0 ORDER BY updated_at DESC",
    )
    fun observeByKb(kbId: String): Flow<List<KnowledgeDocEntity>>

    @Query(
        """
        SELECT id, title
        FROM knowledge_docs WHERE kb_id = :kbId AND is_internal = 0 AND file_type <> :excludedFileType ORDER BY title COLLATE NOCASE, id
        """,
    )
    fun observeStudySources(kbId: String, excludedFileType: String): Flow<List<StudySourceListRow>>

    /** v1.133: 列出所有非 internal 文档(用于跨 KB 检索时的候选集筛选)。 */
    @Query("SELECT * FROM knowledge_docs WHERE is_internal = 0 ORDER BY updated_at DESC")
    fun observeAllUser(): Flow<List<KnowledgeDocEntity>>

    @Query("SELECT EXISTS(SELECT 1 FROM knowledge_docs WHERE $LIBRARY_VISIBILITY)")
    suspend fun hasUserLibraryDocuments(
        attachmentType: String = SessionAttachment.FILE_TYPE,
        attachmentPrefix: String = SessionAttachment.DOC_ID_PREFIX + "%",
    ): Boolean

    @Query(
        """
        SELECT * FROM knowledge_docs
        WHERE $LIBRARY_VISIBILITY
          AND (:escapedQuery = '' OR title LIKE '%' || :escapedQuery || '%' ESCAPE '\'
               OR content LIKE '%' || :escapedQuery || '%' ESCAPE '\')
        ORDER BY updated_at DESC, id DESC
        """,
    )
    fun observeLibraryDocuments(
        escapedQuery: String = "",
        attachmentType: String = SessionAttachment.FILE_TYPE,
        attachmentPrefix: String = SessionAttachment.DOC_ID_PREFIX + "%",
    ): Flow<List<KnowledgeDocEntity>>

    @Query(LIBRARY_DOCUMENT_BY_ID)
    fun observeLibraryDocument(
        id: String,
        attachmentType: String = SessionAttachment.FILE_TYPE,
        attachmentPrefix: String = SessionAttachment.DOC_ID_PREFIX + "%",
    ): Flow<KnowledgeDocEntity?>

    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM knowledge_docs WHERE $LIBRARY_VISIBILITY AND chunk_count > 0
              AND (
                (embedding_model LIKE 'embed:%' AND embedding_model != :currentKey)
                OR (embedding_model NOT LIKE 'embed:%' AND :lastKey IS NOT NULL AND :lastKey != :currentKey)
              )
        )
        """,
    )
    fun observeLibraryEmbeddingMismatch(
        currentKey: String,
        lastKey: String?,
        attachmentType: String = SessionAttachment.FILE_TYPE,
        attachmentPrefix: String = SessionAttachment.DOC_ID_PREFIX + "%",
    ): Flow<Boolean>

    @Query(LIBRARY_DOCUMENT_BY_ID)
    suspend fun getLibraryDocument(
        id: String,
        attachmentType: String = SessionAttachment.FILE_TYPE,
        attachmentPrefix: String = SessionAttachment.DOC_ID_PREFIX + "%",
    ): KnowledgeDocEntity?

    /**
     * 按知识库分页列出文档(不含 internal 文档),排序与 [observeByKb] 一致。
     *
     * keyset 分页:`cursor` 传上一页最后一条的 id,只取排在它后面的行
     * (`updated_at` 更早,同一时间戳则 id 更小)。`cursor` 找不到(文档已删、库被换过)
     * 时子查询给 NULL、比较不成立,本页为空 —— 宁可回空页也不静默跳回第一页。
     */
    @Query(
        """
        SELECT id, title, chunk_count,
               LENGTH(CAST(content AS BLOB)) AS size_bytes,
               created_at, embedding_model
        FROM knowledge_docs
        WHERE kb_id = :kbId AND is_internal = 0
          AND (
            :cursor IS NULL
            OR updated_at < (SELECT updated_at FROM knowledge_docs WHERE id = :cursor)
            OR (
                updated_at = (SELECT updated_at FROM knowledge_docs WHERE id = :cursor)
                AND id < :cursor
            )
          )
        ORDER BY updated_at DESC, id DESC
        LIMIT :limit
        """,
    )
    suspend fun getPageByKb(kbId: String, cursor: String?, limit: Int): List<KnowledgeDocListRow>

    /**
     * v0.23: 全文搜索 — 标题或内容包含 query(大小写不敏感)。
     *
     * M-KB1/M-KB2: 使用 ESCAPE '\' 子句,调用方需先用 [escapeLikeQuery] 转义 query 中的
     * LIKE 通配符(% _ \),否则用户输入的 % _ 会被当作通配符。
     * 知识库数据量小,LIKE 可接受;若后续需要真正的 FTS,可引入 KnowledgeFtsEntity + MATCH。
     */
    @Query(
        """
        SELECT * FROM knowledge_docs
        WHERE (title LIKE '%' || :query || '%' ESCAPE '\' OR content LIKE '%' || :query || '%' ESCAPE '\')
          AND (:includeInternal = 1 OR is_internal = 0)
        ORDER BY updated_at DESC
        """,
    )
    fun search(query: String, includeInternal: Boolean = false): Flow<List<KnowledgeDocEntity>>

    @Query(
        """
        SELECT id, title,
               TRIM(SUBSTR(content, MAX(1, INSTR(LOWER(content), LOWER(:query)) - 40), 180)) AS excerpt
        FROM knowledge_docs
        WHERE $LIBRARY_VISIBILITY
          AND (title LIKE '%' || :escapedQuery || '%' ESCAPE '\' OR content LIKE '%' || :escapedQuery || '%' ESCAPE '\')
        ORDER BY updated_at DESC, id DESC
        LIMIT 50
        """,
    )
    fun searchVisibleDocuments(
        query: String,
        escapedQuery: String = escapeLikeQuery(query),
        attachmentType: String = SessionAttachment.FILE_TYPE,
        attachmentPrefix: String = SessionAttachment.DOC_ID_PREFIX + "%",
    ): Flow<List<KnowledgeSearchRow>>

    /**
     * Every term must occur in the same document. The saved preview and published chunks are
     * both searchable, including documents that predate indexed generations.
     * Keep the legacy guard inside the join key so older SQLite builds preserve the other rows.
     */
    @Query(
        """
        WITH RECURSIVE split(position, term, remaining) AS (
            SELECT 0, '', :normalizedTerms || ' '
            UNION ALL
            SELECT position + 1, SUBSTR(remaining, 1, INSTR(remaining, ' ') - 1),
                   SUBSTR(remaining, INSTR(remaining, ' ') + 1)
            FROM split WHERE remaining != ''
        ),
        terms AS (
            SELECT position, term, LOWER(term) AS folded FROM split WHERE term != ''
        ),
        candidates AS (
            SELECT d.id, d.title, d.content, d.updated_at, d.file_path, d.metadata_json,
                   b.name AS libraryName, g.generationId,
                   a.generationId IS NULL AND d.chunk_count > 0 AS legacyIndexed,
                   NOT EXISTS (
                       SELECT 1 FROM terms t WHERE INSTR(LOWER(d.title), t.folded) = 0
                   ) AS titleMatch
            FROM knowledge_docs d
            LEFT JOIN knowledge_bases b ON b.id = d.kb_id
            LEFT JOIN knowledge_v2_active_generation a ON a.docId = d.id
            LEFT JOIN knowledge_v2_generations g
                ON g.generationId = a.generationId AND g.docId = d.id AND g.state = 'ACTIVE'
            WHERE d.is_internal = 0 AND d.file_type != :attachmentType AND d.id NOT LIKE :attachmentPrefix
              AND (:documentId IS NULL OR d.id = :documentId)
              AND (:restrictDocuments = 0 OR d.id IN (:permittedIds))
              AND NOT EXISTS (
                  SELECT 1 FROM terms t
                  WHERE INSTR(LOWER(d.title), t.folded) = 0
                    AND INSTR(LOWER(d.content), t.folded) = 0
                    AND NOT EXISTS (
                        SELECT 1 FROM knowledge_v2_gen_chunks c
                        WHERE c.generationId = g.generationId AND INSTR(LOWER(c.content), t.folded) > 0
                    )
                    AND NOT EXISTS (
                        SELECT 1 FROM knowledge_chunks c
                        WHERE a.generationId IS NULL AND d.chunk_count > 0
                          AND c.doc_id = d.id AND INSTR(LOWER(c.content), t.folded) > 0
                    )
              )
            ORDER BY titleMatch DESC, d.updated_at DESC, d.id DESC
            LIMIT 50
        ),
        locations AS (
            SELECT d.*, t.term, t.position, t.folded,
                   CASE
                       WHEN INSTR(LOWER(d.content), t.folded) > 0 OR INSTR(LOWER(d.title), t.folded) > 0 THEN NULL
                       WHEN d.generationId IS NOT NULL THEN (
                           SELECT c.id FROM knowledge_v2_gen_chunks c
                           WHERE c.generationId = d.generationId AND INSTR(LOWER(c.content), t.folded) > 0
                           ORDER BY c.chunk_index LIMIT 1
                       )
                       WHEN d.legacyIndexed THEN (
                           SELECT c.id FROM knowledge_chunks c
                           WHERE c.doc_id = d.id AND INSTR(LOWER(c.content), t.folded) > 0
                           ORDER BY c.chunk_index LIMIT 1
                       )
                   END AS chunkId
            FROM candidates d CROSS JOIN terms t
        ),
        passages AS (
            SELECT d.*, c.locator,
                   CASE WHEN d.chunkId IS NULL AND INSTR(LOWER(d.content), d.folded) > 0 THEN d.content
                        ELSE COALESCE(c.content, legacy.content, '')
                   END AS passage
            FROM locations d
            LEFT JOIN knowledge_v2_gen_chunks c ON c.id = d.chunkId AND c.generationId = d.generationId
            LEFT JOIN knowledge_chunks legacy
                ON legacy.id = CASE WHEN d.legacyIndexed THEN d.chunkId END AND legacy.doc_id = d.id
        ),
        windows AS (
            SELECT id, title, libraryName, file_path, metadata_json, term, position, titleMatch, updated_at, passage, locator,
                   MAX(1, INSTR(LOWER(passage), folded) - 36) AS start,
                   MAX(180, LENGTH(term) + 72) AS span
            FROM passages
        )
        SELECT id, title, libraryName, file_path AS filePath, metadata_json AS metadataJson, term,
               COALESCE(
                   CASE WHEN start > 1 THEN '…' ELSE '' END
                   || TRIM(SUBSTR(passage, start, span))
                   || CASE WHEN start + span <= LENGTH(passage) THEN '…' ELSE '' END,
                   ''
               ) AS excerpt, locator
        FROM windows
        ORDER BY titleMatch DESC, updated_at DESC, id DESC, position
        """,
    )
    fun searchLibraryMatches(
        normalizedTerms: String,
        documentId: String?,
        restrictDocuments: Boolean = false,
        permittedIds: List<String> = emptyList(),
        attachmentType: String = SessionAttachment.FILE_TYPE,
        attachmentPrefix: String = SessionAttachment.DOC_ID_PREFIX + "%",
    ): Flow<List<KnowledgeLibraryMatchRow>>

    @Query(
        """
        SELECT c.id AS sourceKey, c.chunk_index AS ordinal, c.content AS text,
               NULLIF(c.locator, '') AS locator, d.updated_at AS updatedAt, d.content_hash AS contentHash
        FROM knowledge_docs d
        JOIN knowledge_v2_active_generation a ON a.docId = d.id
        JOIN knowledge_v2_generations g ON g.generationId = a.generationId AND g.docId = d.id AND g.state = 'ACTIVE'
        LEFT JOIN knowledge_v2_docs v ON v.docId = d.id
        JOIN knowledge_v2_gen_chunks c ON c.generationId = g.generationId
        WHERE d.id = :documentId AND d.is_internal = 0
              AND d.file_type != :attachmentType AND d.id NOT LIKE :attachmentPrefix
              AND ((v.docId IS NULL AND g.revision_id = '') OR
                   (v.ownerType = 'UserLibrary' AND v.ownerId = d.kb_id AND v.current_revision_id = g.revision_id))
        UNION ALL
        SELECT c.id AS sourceKey, c.chunk_index AS ordinal, c.content AS text,
               'chunk:' || (c.chunk_index + 1) AS locator, d.updated_at AS updatedAt, d.content_hash AS contentHash
        FROM knowledge_docs d
        JOIN knowledge_chunks c ON c.doc_id = d.id AND d.chunk_count > 0
        WHERE d.id = :documentId AND d.is_internal = 0
              AND d.file_type != :attachmentType AND d.id NOT LIKE :attachmentPrefix
              AND NOT EXISTS (SELECT 1 FROM knowledge_v2_active_generation a WHERE a.docId = d.id)
        ORDER BY ordinal
        """,
    )
    fun observeKnowledgeBodyIndex(
        documentId: String,
        attachmentType: String = SessionAttachment.FILE_TYPE,
        attachmentPrefix: String = SessionAttachment.DOC_ID_PREFIX + "%",
    ): Flow<List<KnowledgeBodyIndexRow>>

    @Query("SELECT b.name FROM knowledge_docs d JOIN knowledge_bases b ON b.id = d.kb_id WHERE d.id = :documentId")
    fun observeKnowledgeBodyLibraryName(documentId: String): Flow<String?>

    @Query("SELECT * FROM knowledge_docs WHERE id = :id")
    suspend fun getById(id: String): KnowledgeDocEntity?

    @Query("UPDATE knowledge_docs SET title = :title, updated_at = :now WHERE id = :id")
    suspend fun updateTitle(id: String, title: String, now: Long): Int

    @Query("UPDATE knowledge_docs SET metadata_json = :metadataJson, updated_at = :now WHERE id = :id")
    suspend fun updateMetadata(id: String, metadataJson: String, now: Long): Int

    /**
     * v1.133: 按 id 批量查询文档(含 internal 字段)。
     *
     * 用于 [io.zer0.muse.rag.RagService.retrieve] 在向量检索结果回填 isInternal 标记,
     * 替代原 `docId.startsWith("devdoc-")` 硬编码。
     * ids 为空时返回空列表(避免误全表扫)。
     */
    @Query("SELECT * FROM knowledge_docs WHERE id IN (:ids)")
    suspend fun getByIds(ids: List<String>): List<KnowledgeDocEntity>

    /** v1.133: 按 kb_id 批量查询(用于助手绑定的 KB 文档汇总)。 */
    @Query("SELECT * FROM knowledge_docs WHERE kb_id IN (:kbIds) AND is_internal = 0")
    suspend fun getByKbIds(kbIds: List<String>): List<KnowledgeDocEntity>

    @Query("SELECT * FROM knowledge_docs WHERE kb_id IN (:kbIds) AND $LIBRARY_VISIBILITY")
    suspend fun getLibraryDocumentsByKbIds(
        kbIds: List<String>,
        attachmentType: String = SessionAttachment.FILE_TYPE,
        attachmentPrefix: String = SessionAttachment.DOC_ID_PREFIX + "%",
    ): List<KnowledgeDocEntity>

    @Query("SELECT id, file_path, metadata_json FROM knowledge_docs WHERE kb_id = :kbId AND $LIBRARY_VISIBILITY")
    suspend fun getLibraryPlacements(
        kbId: String,
        attachmentType: String = SessionAttachment.FILE_TYPE,
        attachmentPrefix: String = SessionAttachment.DOC_ID_PREFIX + "%",
    ): List<KnowledgeDocumentPlacement>

    @Query("SELECT kb_id, file_path, metadata_json FROM knowledge_docs WHERE $LIBRARY_VISIBILITY")
    fun observeLibraryScopePlacements(
        attachmentType: String = SessionAttachment.FILE_TYPE,
        attachmentPrefix: String = SessionAttachment.DOC_ID_PREFIX + "%",
    ): Flow<List<KnowledgeScopePlacement>>

    /** v2.4.x: 列出全部内部文档(devdoc)，供 seeder 增量建索引。 */
    @Query("SELECT * FROM knowledge_docs WHERE is_internal = 1")
    suspend fun getInternalDocs(): List<KnowledgeDocEntity>

    /** 按知识库 ID 查询内部文档（用于用户画像分域知识库等内部隔离文档）。 */
    @Query("SELECT * FROM knowledge_docs WHERE kb_id = :kbId AND is_internal = 1 ORDER BY updated_at DESC")
    suspend fun getInternalByKb(kbId: String): List<KnowledgeDocEntity>

    /** v1.133: 按 content_hash 查询(增量更新判断)。 */
    @Query("SELECT * FROM knowledge_docs WHERE content_hash = :hash LIMIT 1")
    suspend fun findByContentHash(hash: String): KnowledgeDocEntity?

    /** v1.133: 按 title 模糊匹配(@mention 解析 docId 用)。 */
    @Query(
        "SELECT * FROM knowledge_docs WHERE title LIKE '%' || :titleKeyword || '%' ESCAPE '\\' AND is_internal = 0 LIMIT 5",
    )
    suspend fun findByTitleKeyword(titleKeyword: String): List<KnowledgeDocEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(doc: KnowledgeDocEntity)

    /** Mark a document as unindexed after an interrupted replacement. */
    @Query("UPDATE knowledge_docs SET chunk_count = 0, embedding_model = '' WHERE id = :id")
    suspend fun clearIndexStatus(id: String)

    /**
     * P0-3（审计报告）: 索引替换中途失败后标记为「索引已丢，需重建」。
     *
     * 旧实现失败后调 [clearIndexStatus] 把 chunk_count 清零、embedding_model 清空，
     * UI 看起来只是「未索引」，用户并不知道该文档原本建过索引、现在数据没了。
     *
     * 这里复用 embedding_model 字段写入哨兵值（不新增列，零迁移）：
     *  UI 侧识别 [INDEX_BROKEN_SENTINEL] 后显示可操作的「需重新索引」提示。
     */
    @Query("UPDATE knowledge_docs SET chunk_count = 0, embedding_model = :sentinel WHERE id = :id")
    suspend fun markIndexBroken(id: String, sentinel: String = INDEX_BROKEN_SENTINEL)

    @Query("DELETE FROM knowledge_docs WHERE id = :id")
    suspend fun delete(id: String)

    /**
     * v1.133: 删除指定 KB 下所有文档(连带 chunks 通过外键 ON DELETE CASCADE 或应用层清理)。
     * 调用前应确保已删除所有相关 chunks。
     */
    @Query("DELETE FROM knowledge_docs WHERE kb_id = :kbId")
    suspend fun deleteByKb(kbId: String)

    @Query("DELETE FROM knowledge_chunks WHERE doc_id = :docId")
    suspend fun deleteChunksByDoc(docId: String)

    @Transaction
    suspend fun deleteDocWithChunks(id: String) {
        deleteChunksByDoc(id)
        delete(id)
    }

    @Query("SELECT COUNT(*) FROM knowledge_docs")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM knowledge_docs WHERE $LIBRARY_VISIBILITY")
    fun observeUserVisibleCount(
        attachmentType: String = SessionAttachment.FILE_TYPE,
        attachmentPrefix: String = SessionAttachment.DOC_ID_PREFIX + "%",
    ): Flow<Int>

    suspend fun countUserVisible(): Int = observeUserVisibleCount().first()

    /** v1.133: 统计 KB 下文档数(用于 KB 列表显示)。 */
    @Query("SELECT COUNT(*) FROM knowledge_docs WHERE kb_id = :kbId AND is_internal = 0")
    suspend fun countByKb(kbId: String): Int

    @Query("SELECT * FROM knowledge_docs")
    suspend fun getAll(): List<KnowledgeDocEntity>

    @Query("DELETE FROM knowledge_docs")
    suspend fun deleteAll()

    companion object {
        /** 索引失败哨兵值（写入 embedding_model）。不可能是真实模型 key，不会撞车。 */
        const val INDEX_BROKEN_SENTINEL = "__index_broken__"

        fun escapeLikeQuery(query: String): String = query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
    }
}
