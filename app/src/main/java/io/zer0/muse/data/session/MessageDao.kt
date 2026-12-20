package io.zer0.muse.data.session

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import io.zer0.muse.data.chat.ChatMessageAddress
import kotlinx.coroutines.flow.Flow

internal const val SEARCHABLE_CONVERSATION = "s.deletedAt IS NULL AND s.external_a2a_session = 0 " +
    "AND s.isMiniPhone = 0 AND COALESCE(s.folderId, '') <> '$CARD_FAVORITE_SESSION_MARKER'"

private const val WIDGET_CHAT_VISIBLE = "s.assistantId = :assistantId AND s.archived = 0 AND " +
    SEARCHABLE_CONVERSATION + " AND EXISTS (SELECT 1 FROM assistants a WHERE a.id = s.assistantId AND a.enabled = 1) " +
    "AND NOT EXISTS (SELECT 1 FROM bot_routine_workflow_runs w WHERE w.runId = s.id AND w.originSessionId = s.id)"

// Branch choices can live outside Room. With alternatives present, the widget cannot prove which reply is visible.
private const val WIDGET_CHAT_REPLY = "m.role = 'ASSISTANT' AND m.deletedAt IS NULL AND m.superseded = 0 AND trim(m.content) <> '' " +
    "AND NOT EXISTS (SELECT 1 FROM messages v WHERE v.sessionId = s.id " +
    "AND v.deletedAt IS NULL AND v.superseded = 0 AND (v.variantCount > 1 OR v.variantIndex > 0))"

private const val AGENT_VISIBLE_MESSAGE = "message.deletedAt IS NULL AND message.superseded = 0"
private const val AGENT_RESTART_BOUNDARY = "(message.seq > :boundarySequence AND (" +
    "message.role = 'USER' OR EXISTS (SELECT 1 FROM messages AS request " +
    "WHERE request.sessionId = message.sessionId AND request.id = message.parentMessageId AND request.superseded = 0 " +
    "AND request.role = 'USER' AND request.seq > :boundarySequence)))"

private const val HOME_ASSISTANT_VISIBLE = AGENT_VISIBLE_MESSAGE + " AND message.contextOnly = 0 " +
    "AND (:boundarySequence IS NULL OR " + AGENT_RESTART_BOUNDARY + ")"

// The arrays are written by the message store. Recognize the stored string-list shape without loading its payload.
private const val HOME_MEDIA_WHITESPACE = "char(9) || char(10) || char(13) || ' '"
private const val HOME_MEDIA_OPEN = ", " + HOME_MEDIA_WHITESPACE + "), 1, 1) = '['"
private const val HOME_MEDIA_HEAD = ", " + HOME_MEDIA_WHITESPACE + "), 2), " +
    HOME_MEDIA_WHITESPACE + "), 1, 1) = '\"'"
private const val HOME_MEDIA_END = ", " + HOME_MEDIA_WHITESPACE + "), -1) = ']'"
private const val HOME_REPLY_COLUMNS = "message.id, message.content, (" +
    "(substr(ltrim(message.imageUrlsJson" + HOME_MEDIA_OPEN +
    " AND substr(ltrim(substr(ltrim(message.imageUrlsJson" + HOME_MEDIA_HEAD +
    " AND substr(rtrim(message.imageUrlsJson" + HOME_MEDIA_END + ") OR " +
    "(substr(ltrim(message.imageBase64Json" + HOME_MEDIA_OPEN +
    " AND substr(ltrim(substr(ltrim(message.imageBase64Json" + HOME_MEDIA_HEAD +
    " AND substr(rtrim(message.imageBase64Json" + HOME_MEDIA_END + ") OR " +
    "(substr(ltrim(message.citationUrlsJson" + HOME_MEDIA_OPEN +
    " AND substr(ltrim(substr(ltrim(message.citationUrlsJson" + HOME_MEDIA_HEAD +
    " AND substr(rtrim(message.citationUrlsJson" + HOME_MEDIA_END + ")" +
    ") AS hasMedia"
private const val HOME_REPLY_SCOPE = " FROM messages AS message WHERE message.sessionId = :sessionId " +
    "AND message.role = 'ASSISTANT' AND " + HOME_ASSISTANT_VISIBLE
private const val HOME_REPLY_ORDER = " ORDER BY CASE WHEN message.commitSeq > 0 THEN message.commitSeq ELSE message.seq END DESC, " +
    "message.createdAt DESC, message.id DESC LIMIT :limit"

private const val EFFECTIVE_MESSAGE_SEQUENCE = "(CASE WHEN commitSeq > 0 THEN commitSeq ELSE seq END)"
private const val HISTORY_BEFORE_CURSOR = "(" + EFFECTIVE_MESSAGE_SEQUENCE + " < :sequence OR (" +
    EFFECTIVE_MESSAGE_SEQUENCE + " = :sequence AND (createdAt < :createdAt OR (createdAt = :createdAt AND id < :messageId))))"
private const val HISTORY_AFTER_CURSOR = "(" + EFFECTIVE_MESSAGE_SEQUENCE + " > :sequence OR (" +
    EFFECTIVE_MESSAGE_SEQUENCE + " = :sequence AND (createdAt > :createdAt OR (createdAt = :createdAt AND id > :messageId))))"

/** 角色消息计数(统计面板用)。 */
data class RoleCount(
    val role: String,
    val cnt: Int,
)

/** 单会话实测用量合计（provider 返回的 token 数，非本地估算）。 */
data class SessionUsageAggregate(
    val requests: Int,
    val promptTokens: Long,
    val completionTokens: Long,
)

/** Phase 10.3: 搜索结果 JOIN 投影(消息 + 会话标题,避免 N+1 查询)。 */
data class MessageSearchJoin(
    val messageId: String,
    val sessionId: String,
    val content: String,
    val role: String,
    val createdAt: Long,
    val sessionTitle: String,
)

/**
 * 消息数据访问对象。
 */
@Dao
interface MessageDao {
    @Query(
        "UPDATE messages SET reasoningReceiptJson = :receipt WHERE sessionId = :session AND id = :question " +
            "AND role = 'USER' AND superseded = 0 AND deletedAt IS NULL AND reasoningReceiptJson IS :previous",
    )
    suspend fun updateTaskReceipt(session: String, question: String, previous: String?, receipt: String): Int

    @Query(
        """SELECT m.id AS question, m.reasoningReceiptJson AS receipt, COALESCE(e.sequence, 0) AS revision
        FROM messages m JOIN sessions s ON s.id = m.sessionId
        LEFT JOIN bot_events e ON :bot AND e.dedupeKey = 'input:' || m.id AND e.botId = :assistant
          AND e.originSessionId = m.sessionId AND e.kind = 'UserInputReceived'
        WHERE m.sessionId = :session AND m.role = 'USER' AND m.superseded = 0 AND m.deletedAt IS NULL
          AND m.reasoningReceiptJson LIKE '%"taskFollowUp"%'
          AND s.assistantId = :assistant AND s.deletedAt IS NULL AND s.archived = 0 AND s.external_a2a_session = 0 AND s.isMiniPhone = 0
          AND (:bot = 0 OR (s.isAgentSession AND EXISTS (
              SELECT 1 FROM bot_bindings b WHERE b.botId = :assistant AND b.assistantId = :assistant
              AND b.enabled AND b.canonicalAgentSessionId = :session
          ) AND e.sequence > COALESCE((SELECT MAX(sequence) FROM bot_events WHERE botId = :assistant
              AND originSessionId = :session AND kind = 'ContextRestarted'), 0)))""",
    )
    fun observeTaskReceipts(session: String, assistant: String, bot: Boolean): Flow<List<TaskReceiptRow>>



    /** 观察指定会话的全部消息(按 seq 单调序列升序)。备份导出用,需全量加载。 */
    @Query(
        "SELECT * FROM messages WHERE sessionId = :sessionId ORDER BY CASE WHEN commitSeq > 0 THEN commitSeq ELSE seq END ASC, createdAt ASC, id ASC",
    )
    fun observeBySession(sessionId: String): Flow<List<MessageEntity>>

    @Query(
        """
        SELECT id, role, createdAt, seq, commitSeq, variantGroupId, variantIndex, variantCount,
               parentGroupId, parentMessageId, toolCallInfoJson, callReceiptJson
        FROM messages WHERE sessionId = :sessionId AND deletedAt IS NULL AND superseded = 0
        ORDER BY CASE WHEN commitSeq > 0 THEN commitSeq ELSE seq END ASC, createdAt ASC, id ASC
        """,
    )
    suspend fun getBriefingTreeRows(sessionId: String): List<DailyBriefingTreeRow>

    /**
     * H-SESS3: 观察指定会话最近 limit 条消息(按 createdAt 升序),UI 流式渲染用。
     *
     * 避免长会话全量加载导致 OOM:子查询先按 DESC 取最近 limit 条,
     * 外层再按 ASC 排序,保证返回的是「最近 limit 条」且按时间正序展示。
     * 更早的历史由 [getOlderBySession] 分页加载。limit 由调用方传入
     * (如 [SessionRepository.OBSERVE_LIMIT])。
     */
    @Query(
        "SELECT * FROM (SELECT * FROM messages WHERE sessionId = :sessionId AND deletedAt IS NULL AND superseded = 0 ORDER BY CASE WHEN commitSeq > 0 THEN commitSeq ELSE seq END DESC, createdAt DESC, id DESC LIMIT :limit) ORDER BY CASE WHEN commitSeq > 0 THEN commitSeq ELSE seq END ASC, createdAt ASC, id ASC",
    )
    fun observeRecentBySession(sessionId: String, limit: Int): Flow<List<MessageEntity>>

    /**
     * v1.53-A1: 窗口加载 — 取指定会话最近 limit 条消息(按 createdAt 降序取,再在内存里反转)。
     *
     * 用于初始加载时分页:只取最近 PAGE_SIZE 条,避免一次性加载全部导致卡顿/OOM。
     * 返回顺序为降序(最新在前),调用方需自行 reversed()。
     */
    @Query(
        "SELECT * FROM messages WHERE sessionId = :sessionId AND deletedAt IS NULL AND superseded = 0 ORDER BY CASE WHEN commitSeq > 0 THEN commitSeq ELSE seq END DESC, createdAt DESC, id DESC LIMIT :limit",
    )
    suspend fun getRecentBySession(sessionId: String, limit: Int): List<MessageEntity>

    @Query(
        "SELECT message.* FROM messages AS message WHERE message.sessionId = :sessionId " +
            "AND " + AGENT_VISIBLE_MESSAGE + " AND " + AGENT_RESTART_BOUNDARY + " " +
            "ORDER BY CASE WHEN message.commitSeq > 0 THEN message.commitSeq ELSE message.seq END DESC, " +
            "message.createdAt DESC, message.id DESC LIMIT :limit",
    )
    suspend fun getRecentAgentContextMessages(sessionId: String, boundarySequence: Long, limit: Int): List<MessageEntity>

    /** 计划历史恢复用:只读取带工具展示信息的消息,避免为恢复计划加载整段长会话。 */
    @Query(
        "SELECT * FROM messages WHERE sessionId = :sessionId AND superseded = 0 AND toolCallInfoJson IS NOT NULL " +
            "ORDER BY CASE WHEN commitSeq > 0 THEN commitSeq ELSE seq END ASC, createdAt ASC, id ASC",
    )
    suspend fun getToolCallMessagesBySession(sessionId: String): List<MessageEntity>

    /**
     * v1.53-A1: 窗口加载 — 取指定会话 "有效序列" < beforeSeq 的前 limit 条消息(降序)。
     *
     * 用于上滑加载更多:以当前列表最早一条消息的有效序列(commitSeq>0 取 commitSeq,
     * 否则取 seq)为锚点,取更早的历史。过滤键与排序键同源(同为
     * CASE WHEN commitSeq > 0 THEN commitSeq ELSE seq END),避免 createdAt 在
     * REPLACE(编辑/重生成/中断恢复)时被刷新导致的分页重复/漏消息。
     * 返回顺序为降序(最新在前),调用方需自行 reversed()。
     */
    @Query(
        "SELECT * FROM messages WHERE sessionId = :sessionId AND deletedAt IS NULL AND superseded = 0 " +
            "AND (CASE WHEN commitSeq > 0 THEN commitSeq ELSE seq END) < :beforeSeq " +
            "ORDER BY CASE WHEN commitSeq > 0 THEN commitSeq ELSE seq END DESC, createdAt DESC, id DESC " +
            "LIMIT :limit",
    )
    suspend fun getOlderBySession(sessionId: String, beforeSeq: Long, limit: Int): List<MessageEntity>

    @Query(
        "SELECT * FROM messages WHERE sessionId = :sessionId AND deletedAt IS NULL AND superseded = 0 AND " + HISTORY_BEFORE_CURSOR + " " +
            "ORDER BY " + EFFECTIVE_MESSAGE_SEQUENCE + " DESC, createdAt DESC, id DESC LIMIT :limit",
    )
    suspend fun getOlderHistoryWindow(
        sessionId: String,
        sequence: Long,
        createdAt: Long,
        messageId: String,
        limit: Int,
    ): List<MessageEntity>

    @Query(
        "SELECT * FROM messages WHERE sessionId = :sessionId AND deletedAt IS NULL AND superseded = 0 AND " + HISTORY_AFTER_CURSOR + " " +
            "ORDER BY " + EFFECTIVE_MESSAGE_SEQUENCE + " ASC, createdAt ASC, id ASC LIMIT :limit",
    )
    suspend fun getNewerHistoryWindow(
        sessionId: String,
        sequence: Long,
        createdAt: Long,
        messageId: String,
        limit: Int,
    ): List<MessageEntity>

    @Query(
        "SELECT id FROM messages WHERE sessionId = :sessionId AND deletedAt IS NULL AND superseded = 0 AND role IN ('USER', 'ASSISTANT') " +
            "ORDER BY CASE WHEN :descending THEN " + EFFECTIVE_MESSAGE_SEQUENCE + " END DESC, " +
            "CASE WHEN NOT :descending THEN " + EFFECTIVE_MESSAGE_SEQUENCE + " END ASC, " +
            "CASE WHEN :descending THEN createdAt END DESC, CASE WHEN NOT :descending THEN createdAt END ASC, " +
            "CASE WHEN :descending THEN id END DESC, CASE WHEN NOT :descending THEN id END ASC LIMIT :limit OFFSET :start",
    )
    suspend fun getToolPkgChatMessageIds(sessionId: String, limit: Int, start: Int, descending: Boolean): List<String>

    @Query(
        "SELECT id, content, " + EFFECTIVE_MESSAGE_SEQUENCE + " AS sequence, createdAt FROM messages " +
            "WHERE sessionId = :sessionId AND deletedAt IS NULL AND superseded = 0 AND role IN ('USER', 'ASSISTANT') " +
            "AND (:sequence IS NULL OR " + HISTORY_BEFORE_CURSOR + ") " +
            "ORDER BY " + EFFECTIVE_MESSAGE_SEQUENCE + " DESC, createdAt DESC, id DESC LIMIT :limit",
    )
    suspend fun getChatSearchTexts(
        sessionId: String,
        sequence: Long?,
        createdAt: Long?,
        messageId: String?,
        limit: Int,
    ): List<MessageSearchText>

    @Query(
        "SELECT * FROM messages WHERE sessionId = :sessionId AND role = 'USER' AND deletedAt IS NULL AND superseded = 0 AND (" +
            EFFECTIVE_MESSAGE_SEQUENCE + " < :sequence OR (" + EFFECTIVE_MESSAGE_SEQUENCE + " = :sequence " +
            "AND (createdAt < :createdAt OR (createdAt = :createdAt AND id < :messageId)))) " +
            "ORDER BY " + EFFECTIVE_MESSAGE_SEQUENCE + " DESC, createdAt DESC, id DESC LIMIT 1",
    )
    suspend fun getHistoryUserBefore(sessionId: String, sequence: Long, createdAt: Long, messageId: String): MessageEntity?

    @Query(
        "SELECT * FROM messages WHERE sessionId = :sessionId AND role = :role AND deletedAt IS NULL AND superseded = 0 " +
            "AND (id IN (:refs) OR variantGroupId IN (:refs))",
    )
    suspend fun getHistoryVersions(sessionId: String, role: String, refs: List<String>): List<MessageEntity>

    @Query(
        "SELECT EXISTS(SELECT 1 FROM messages WHERE sessionId = :sessionId AND deletedAt IS NULL AND superseded = 0 " +
            "AND role IN ('USER', 'ASSISTANT') AND (variantCount > 1 OR variantIndex > 0))",
    )
    suspend fun hasChatVariants(sessionId: String): Boolean

    @Query(
        "SELECT * FROM messages WHERE sessionId = :sessionId AND role = 'ASSISTANT' AND deletedAt IS NULL AND superseded = 0 " +
            "AND (parentGroupId IN (:refs) OR parentMessageId IN (:refs))",
    )
    suspend fun getHistoryReplies(sessionId: String, refs: List<String>): List<MessageEntity>

    @Query(
        "SELECT * FROM messages WHERE sessionId = :sessionId AND deletedAt IS NULL AND superseded = 0 " +
            "AND parentMessageId IN (:anchors) AND variantGroupId = 'delegation-receipt:' || id",
    )
    suspend fun getAnchoredDelegationReceipts(sessionId: String, anchors: List<String>): List<MessageEntity>

    @Query(
        "WITH next_question AS (" +
            "SELECT " + EFFECTIVE_MESSAGE_SEQUENCE + " AS boundarySequence, createdAt AS boundaryTime, id AS boundaryId " +
            "FROM messages WHERE sessionId = :sessionId AND role = 'USER' AND deletedAt IS NULL AND superseded = 0 " +
            "AND " + HISTORY_AFTER_CURSOR + " " +
            "ORDER BY boundarySequence, boundaryTime, boundaryId LIMIT 1) " +
            "SELECT * FROM messages WHERE sessionId = :sessionId AND role = 'ASSISTANT' AND deletedAt IS NULL AND superseded = 0 " +
            "AND parentGroupId IS NULL AND parentMessageId IS NULL " +
            "AND " + HISTORY_AFTER_CURSOR + " " +
            "AND NOT EXISTS (SELECT 1 FROM next_question WHERE boundarySequence < " + EFFECTIVE_MESSAGE_SEQUENCE +
            " OR (boundarySequence = " + EFFECTIVE_MESSAGE_SEQUENCE + " AND (boundaryTime < createdAt " +
            "OR (boundaryTime = createdAt AND boundaryId <= id))))",
    )
    suspend fun getHistoryUnlinkedReplies(sessionId: String, sequence: Long, createdAt: Long, messageId: String): List<MessageEntity>

    /** v1.53-A1: 会话消息总数(分页判断 hasMoreHistory 用)。 */
    @Query("SELECT COUNT(*) FROM messages WHERE sessionId = :sessionId AND deletedAt IS NULL AND superseded = 0")
    suspend fun countBySession(sessionId: String): Int

    @Query("SELECT id FROM messages WHERE sessionId = :sessionId AND deletedAt IS NULL AND superseded = 0 ORDER BY seq, createdAt, id LIMIT 1 OFFSET :offset")
    suspend fun getSessionMessageIdAtOffset(sessionId: String, offset: Long): String?

    /** v92: 会话内最大 seq(新消息分配 seq 用)。 */
    @Query("SELECT COALESCE(MAX(seq), 0) FROM messages WHERE sessionId = :sessionId")
    suspend fun getMaxSeq(sessionId: String): Long

    /**
     * v1.58/v2.4: 查询会话中到指定锚点为止(含)的全部消息(升序),用于对话分叉 Fork。
     *
     * 分叉边界必须与会话读取排序使用同一个复合键。仅按 createdAt 截断会把同一毫秒内
     * 锚点之后的消息一并复制,而流式写入和批量导入都可能产生相同时间戳。
     */
    @Query(
        """
        SELECT * FROM messages
        WHERE sessionId = :sessionId AND superseded = 0
          AND (
            (CASE WHEN commitSeq > 0 THEN commitSeq ELSE seq END) < :untilOrder
            OR (
              (CASE WHEN commitSeq > 0 THEN commitSeq ELSE seq END) = :untilOrder
              AND createdAt < :untilCreatedAt
            )
            OR (
              (CASE WHEN commitSeq > 0 THEN commitSeq ELSE seq END) = :untilOrder
              AND createdAt = :untilCreatedAt
              AND id <= :untilMessageId
            )
          )
        ORDER BY CASE WHEN commitSeq > 0 THEN commitSeq ELSE seq END ASC, createdAt ASC, id ASC
        """,
    )
    suspend fun getUpToBySession(sessionId: String, untilOrder: Long, untilCreatedAt: Long, untilMessageId: String): List<MessageEntity>

    /** 插入消息(冲突时替换,支持流式更新 assistant 消息)。 */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(message: MessageEntity)

    /** 每日总结用:取指定时间区间内的用户消息(升序,限量)。 */
    @Query(
        "SELECT * FROM messages WHERE role = 'USER' AND superseded = 0 AND createdAt >= :fromCreatedAt AND createdAt < :toCreatedAt ORDER BY createdAt ASC, rowid ASC LIMIT :limit",
    )
    suspend fun getUserMessagesBetween(fromCreatedAt: Long, toCreatedAt: Long, limit: Int): List<MessageEntity>

    @Query(
        """
        SELECT messages.* FROM messages INNER JOIN sessions ON sessions.id = messages.sessionId
        WHERE messages.role = 'USER' AND messages.deletedAt IS NULL AND messages.superseded = 0 AND sessions.deletedAt IS NULL
          AND sessions.ignoreMemory = 0 AND sessions.isMiniPhone = 0 AND sessions.external_a2a_session = 0
          AND messages.createdAt >= :from AND messages.createdAt < :until
          AND (TRIM(messages.content) != '' OR messages.imageBase64Json LIKE '%file://%')
        ORDER BY messages.createdAt DESC, messages.id DESC LIMIT 40
        """,
    )
    suspend fun getBriefingSourceCandidates(from: Long, until: Long): List<MessageEntity>

    /** 兼容其他调用方的下界查询。 */
    @Query("SELECT * FROM messages WHERE role = 'USER' AND superseded = 0 AND createdAt >= :fromCreatedAt ORDER BY createdAt ASC, rowid ASC LIMIT :limit")
    suspend fun getUserMessagesSince(fromCreatedAt: Long, limit: Int): List<MessageEntity>

    /** 批量插入。 */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(messages: List<MessageEntity>)

    /** 删除指定会话的全部消息(会话删除时级联触发,也可手动调)。 */
    @Query("DELETE FROM messages WHERE sessionId = :sessionId")
    suspend fun deleteBySession(sessionId: String)

    /** 级联删除会话前读取消息 id,供清理落盘的图片 sidecar。 */
    @Query("SELECT id FROM messages WHERE sessionId = :sessionId")
    suspend fun getMessageIdsBySessionId(sessionId: String): List<String>

    @Query("SELECT id FROM messages WHERE sessionId = :sessionId AND deletedAt IS NULL AND superseded = 0 AND id IN (:ids)")
    suspend fun getVisibleMessageIds(sessionId: String, ids: List<String>): List<String>

    /** 全量硬删除前读取消息 id,供清理图片 sidecar。 */
    @Query("SELECT id FROM messages")
    suspend fun getAllMessageIds(): List<String>

    @Query(
        "SELECT m.id FROM messages m JOIN sessions s ON s.id = m.sessionId WHERE COALESCE(s.folderId, '') <> '$CARD_FAVORITE_SESSION_MARKER'",
    )
    suspend fun getConversationMessageIds(): List<String>

    /** 备份恢复成功后确认仍被消息引用的落盘图片路径。 */
    @Query(
        """
        SELECT imageBase64Json FROM messages
        WHERE imageBase64Json LIKE '%file://%'
        """,
    )
    suspend fun getMessagesWithPersistedImagePaths(): List<String>

    @Query(
        "SELECT rowid AS position, imageBase64Json, imageUrlsJson FROM messages " +
            "WHERE rowid >= :start AND (imageBase64Json != '[]' OR imageUrlsJson != '[]') ORDER BY rowid LIMIT 8",
    )
    suspend fun imageReferencePage(start: Long): List<ImageReferenceRow>

    suspend fun getMessageImageFileReferences(): List<String> = collectImageReferences(::imageReferencePage)

    @Query(
        "SELECT imageBase64Json FROM messages WHERE id IN (:ids) " +
            "UNION ALL SELECT imageUrlsJson FROM messages WHERE id IN (:ids)",
    )
    suspend fun imageReferencesForDeletion(ids: List<String>): List<String>

    /** v2.6.16: 当前仍被消息引用的语音音频引用（清理孤儿语音文件时作为白名单）。 */
    @Query("SELECT voiceUri FROM messages WHERE voiceUri IS NOT NULL")
    suspend fun getReferencedVoiceUris(): List<String>

    @Query(
        "UPDATE messages SET superseded = 1, contextOnly = :contextOnly, " +
            "parentMessageId = COALESCE(parentMessageId, :knownParent) " +
            "WHERE sessionId = :sessionId AND id = :id AND deletedAt IS NULL AND superseded = 0 " +
            "AND (:contextOnly = 0 OR (favorite = 0 AND role = 'USER'))",
    )
    suspend fun retireMessage(sessionId: String, id: String, contextOnly: Boolean = false, knownParent: String? = null): Int

    @Query(
        "SELECT EXISTS(SELECT 1 FROM messages WHERE sessionId = :sessionId AND id <> :id AND deletedAt IS NULL " +
            "AND (parentMessageId = :id OR parentGroupId = :id) AND (favorite = 1 OR superseded = 1))",
    )
    suspend fun hasRetainedChild(sessionId: String, id: String): Boolean

    /** v1.48: 按 id 删除单条消息(长按菜单删除误发消息用)。同时清理 FTS 索引。 */
    @Query("DELETE FROM messages WHERE id = :messageId")
    suspend fun deleteById(messageId: String)

    /** v1.0.80 (T-4): 查父消息的所有子消息(删除 user 消息时级联删除其 assistant 回复)。 */
    @Query("SELECT * FROM messages WHERE parentGroupId = :parentId OR parentMessageId = :parentId")
    suspend fun getChildrenByParentId(parentId: String): List<MessageEntity>

    @Query(
        "SELECT id, role, createdAt, seq, commitSeq, variantGroupId, variantIndex, parentGroupId, parentMessageId " +
            "FROM messages WHERE sessionId = :sessionId AND deletedAt IS NULL AND (:includeSuperseded OR superseded = 0) " +
            "ORDER BY " + EFFECTIVE_MESSAGE_SEQUENCE + " ASC, createdAt ASC, id ASC",
    )
    suspend fun getChatMessageAddresses(sessionId: String, includeSuperseded: Boolean = false): List<ChatMessageAddress>

    /** 按 id 删除单条消息(编辑/重生成时截断用)。 */
    @Query("DELETE FROM messages WHERE sessionId = :sessionId AND superseded = 0 AND createdAt >= :fromCreatedAt")
    suspend fun deleteFromCreatedAt(sessionId: String, fromCreatedAt: Long)

    /** 截断前取被删消息里最小的 seq —— 用于判断摘要覆盖范围是否被破坏。 */
    @Query(
        "SELECT MIN(seq) FROM messages WHERE sessionId = :sessionId AND superseded = 0 AND createdAt >= :fromCreatedAt",
    )
    suspend fun minSeqFromCreatedAt(sessionId: String, fromCreatedAt: Long): Long?

    /** 取指定会话的最后一条消息。 */
    @Query("SELECT * FROM messages WHERE sessionId = :sessionId AND deletedAt IS NULL AND superseded = 0 ORDER BY createdAt DESC LIMIT 1")
    suspend fun getLastBySession(sessionId: String): MessageEntity?

    @Query("SELECT rowid FROM messages WHERE sessionId = :sessionId AND id = :id")
    suspend fun translationRowId(sessionId: String, id: String): Long?

    @Query(
        "UPDATE messages SET translationsJson = :translationsJson WHERE sessionId = :sessionId " +
            "AND id = :id AND rowid = :rowId AND deletedAt IS NULL AND superseded = 0",
    )
    suspend fun updateTranslations(sessionId: String, id: String, rowId: Long, translationsJson: String): Int

    /** 按 id 取单条消息(编辑助手消息用)。 */
    @Query("SELECT * FROM messages WHERE sessionId = :sessionId AND id = :messageId LIMIT 1")
    suspend fun getById(sessionId: String, messageId: String): MessageEntity?

    @Query("SELECT * FROM messages WHERE id IN (:messageIds)")
    suspend fun getByIds(messageIds: List<String>): List<MessageEntity>

    /** v1.107: 只按 messageId 取单条消息(删除时查 sessionId 用于冗余计数维护)。 */
    @Query("SELECT * FROM messages WHERE id = :messageId LIMIT 1")
    suspend fun getByMessageId(messageId: String): MessageEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM messages WHERE id = :id)")
    suspend fun containsMessageId(id: String): Boolean

    /** P3-16: 取全局最近一条 assistant 消息(桌面对话小部件用,跨会话)。 */
    @Query("SELECT * FROM messages WHERE role = 'ASSISTANT' AND superseded = 0 ORDER BY createdAt DESC LIMIT 1")
    suspend fun getLastAssistantMessage(): MessageEntity?

    /**
     * v1.0.4: 取全局最近 N 条 assistant 消息(跨会话,情绪追踪 / 报告页用)。
     *
     * 用于 [io.zer0.muse.data.emotion.MoodParser] 从消息内容中解析 `<mood>` 标签,
     * 聚合情绪趋势展示在报告页。
     */
    @Query("SELECT * FROM messages WHERE role = 'ASSISTANT' AND superseded = 0 ORDER BY createdAt DESC LIMIT :limit")
    suspend fun getRecentAssistantMessages(limit: Int): List<MessageEntity>

    /**
     * LIKE 兜底搜索:仅当 FTS 无法覆盖该 query(无可索引 token / 单字)或 FTS 查询异常时使用。
     *
     * 单条 SQL JOIN sessions 一次取回会话标题(无逐条补查的 N+1);返回 [MessageSearchJoin]
     * (含 content 原文),由 Repository 层用 buildSnippet 基于原文构建
     * [SearchResult.contentSnippet],与 FTS 路径片段语义一致。
     *
     * 性能说明:LIKE 是全表扫描,天然慢于 FTS;这里通过 (a) 只在前述边界触发、
     * (b) [limit] 上界把代价限制在有界范围,故保留为兜底而非强行改走 FTS。
     *
     * @param pattern 已转义的 LIKE 模式串(如 %keyword%),配合 ESCAPE '\'
     * @param limit 最大返回条数(默认 50)
     */
    @Query(
        """
        SELECT
            m.id as messageId,
            m.sessionId as sessionId,
            m.content as content,
            m.role as role,
            m.createdAt as createdAt,
            s.title as sessionTitle
        FROM messages m
        JOIN sessions s ON m.sessionId = s.id
        WHERE $SEARCHABLE_CONVERSATION AND m.deletedAt IS NULL AND m.superseded = 0 AND m.content LIKE :pattern ESCAPE '\'
          AND (:recallAssistant IS NULL OR (s.assistantId = :recallAssistant AND s.ignoreMemory = 0
               AND m.role IN ('USER', 'ASSISTANT')))
        ORDER BY m.createdAt DESC
        LIMIT :limit
    """,
    )
    suspend fun searchMessageContentLike(pattern: String, limit: Int = 50, recallAssistant: String? = null): List<MessageSearchJoin>

    /** LIKE fallback restricted to one session and user-visible conversation roles. */
    @Query(
        """
        SELECT
            m.id as messageId,
            m.sessionId as sessionId,
            m.content as content,
            m.role as role,
            m.createdAt as createdAt,
            s.title as sessionTitle
        FROM messages m
        JOIN sessions s ON m.sessionId = s.id
        WHERE m.sessionId = :sessionId
          AND s.deletedAt IS NULL
          AND s.ignoreMemory = 0
          AND m.deletedAt IS NULL AND m.superseded = 0
          AND m.role IN ('USER', 'ASSISTANT')
          AND m.content LIKE :pattern ESCAPE '\'
        ORDER BY m.createdAt DESC
        LIMIT :limit
        """,
    )
    suspend fun searchMessageContentLikeInSession(sessionId: String, pattern: String, limit: Int = 50): List<MessageSearchJoin>

    /** 消息总数流(统计面板用)。 */
    @Query("SELECT COUNT(*) FROM messages")
    fun observeCount(): Flow<Int>

    // ── v1.0.30: 变体管理 ──

    /** 获取同一变体组的所有消息（按 variantIndex 排序）。 */
    @Query("SELECT * FROM messages WHERE variantGroupId = :groupId AND superseded = 0 ORDER BY variantIndex ASC")
    suspend fun getVariants(groupId: String): List<MessageEntity>

    /** 更新变体组内所有消息的 variantCount。 */
    @Query("UPDATE messages SET variantCount = :count WHERE variantGroupId = :groupId AND superseded = 0")
    suspend fun updateVariantCount(groupId: String, count: Int)

    @Query(
        "SELECT COUNT(*) FROM messages WHERE sessionId = :sessionId AND role = :role AND deletedAt IS NULL AND superseded = 0 " +
            "AND (variantGroupId = :groupId OR (variantGroupId IS NULL AND id = :groupId))",
    )
    suspend fun countActiveVariants(sessionId: String, groupId: String, role: String): Int

    @Query(
        "UPDATE messages SET variantGroupId = :groupId, variantCount = :count, " +
            "parentGroupId = COALESCE(:parentId, parentGroupId) " +
            "WHERE sessionId = :sessionId AND role = :role AND deletedAt IS NULL AND superseded = 0 " +
            "AND (variantGroupId = :groupId OR (variantGroupId IS NULL AND id = :groupId))",
    )
    suspend fun normalizeActiveVariantGroup(sessionId: String, groupId: String, role: String, count: Int, parentId: String? = null)

    @Query(
        "UPDATE messages SET parentGroupId = :parentId " +
            "WHERE sessionId = :sessionId AND id = :replyId AND role = 'ASSISTANT' AND deletedAt IS NULL AND superseded = 0",
    )
    suspend fun pinReplyToQuestionVersion(sessionId: String, replyId: String, parentId: String)

    /** 清空全部消息(备份恢复时用,Android 16 禁止 execSQL DML)。 */
    @Query("DELETE FROM messages")
    suspend fun deleteAll()

    /** 取全部消息(rebuild 索引用,只取 id + content)。 */
    @Query("SELECT COUNT(*) FROM messages WHERE superseded = 0")
    suspend fun countIndexableMessages(): Int

    @Query("SELECT id, content FROM messages WHERE superseded = 0")
    suspend fun getAllForFtsRebuild(): List<FtsRebuildRow>

    @Query("SELECT id, content FROM messages WHERE sessionId = :sessionId AND superseded = 0")
    suspend fun getForFtsRebuildInSession(sessionId: String): List<FtsRebuildRow>

    /**
     * 取最近 [limit] 条消息(id + content,按 createdAt 降序)。FTS 一致性内容抽查用。
     *
     * C-23: ensureFtsIndexConsistent 的行数相等但内容可能漂移时,抽样最近消息做
     * 内容级 MATCH 校验。最近消息是编辑/重生成最常触达的区域,抽样命中率最高;
     * 有界 limit 避免全量加载(full rebuild 才需要 getAllForFtsRebuild)。
     */
    @Query(
        "SELECT m.id, m.content FROM messages m JOIN sessions s ON m.sessionId = s.id " +
            "WHERE s.deletedAt IS NULL AND s.external_a2a_session = 0 AND m.superseded = 0 ORDER BY m.createdAt DESC LIMIT :limit",
    )
    suspend fun getFtsSample(limit: Int): List<FtsRebuildRow>

    /** Phase 10.3: messages 表行数(ensureFtsIndexConsistent 比较用)。 */
    @Query("SELECT COUNT(*) FROM messages")
    suspend fun countMessages(): Int

    /** 各角色消息数(统计面板用)。 */
    @Query("SELECT role, COUNT(*) as cnt FROM messages GROUP BY role")
    suspend fun countByRole(): List<RoleCount>

    /**
     * v0.46: 统计热力图用 — 查询所有 user 消息的 createdAt 时间戳。
     * 用于在 ViewModel 层 groupBy 日期,统计每日消息数。
     * 只查 user 消息(用户主动行为),不查 assistant/system/tool。
     *
     * role 字段存的是 MessageRole.USER.name(大写 enum name,如 "USER"),
     * 与 [getLastAssistantMessage] 的 `role = 'ASSISTANT'` 写法保持一致。
     */
    @Query("SELECT createdAt FROM messages WHERE role = 'USER'")
    suspend fun getAllUserMessageTimestamps(): List<Long>

    @Query("SELECT COUNT(*) FROM messages WHERE role = 'USER'")
    suspend fun countUserMessages(): Int

    /**
     * v1.104 U8: 统计页时间范围筛选用 — 查询全部 ASSISTANT 消息的 createdAt 时间戳。
     *
     * 与 [getAllUserMessageTimestamps] 对称,供 ViewModel 在内存按 timeRange 过滤后
     * 计算 totalAiMessages(避免依赖 countByRole 的全量聚合)。
     */
    @Query("SELECT createdAt FROM messages WHERE role = 'ASSISTANT'")
    suspend fun getAllAssistantMessageTimestamps(): List<Long>

    /**
     * v0.46: 统计页用 — 查询全部消息(不限角色)的 createdAt 时间戳。
     * 用于统计总消息数 / 本周 / 本月 / 平均每日 / 每周趋势等衍生指标,
     * 在 ViewModel 层 groupBy 日期后计算。
     */
    @Query("SELECT createdAt FROM messages")
    suspend fun getAllMessageTimestamps(): List<Long>

    /**
     * Phase 8.3: 设置消息收藏状态。
     */
    @Query("UPDATE messages SET favorite = :favorite WHERE id = :id AND contextOnly = 0")
    suspend fun setFavorite(id: String, favorite: Boolean)

    @Query(
        "SELECT m.id, m.sessionId, m.favorite, m.favoriteTag, m.createdAt FROM messages m JOIN sessions s ON m.sessionId = s.id " +
            "WHERE m.id IN (:ids) AND m.contextOnly = 0 AND m.deletedAt IS NULL AND s.deletedAt IS NULL",
    )
    suspend fun getFavoriteMessageStates(ids: List<String>): List<MessageFavoriteState>

    @Query(
        "SELECT id, sessionId, favorite, favoriteTag, createdAt FROM messages WHERE sessionId = :sessionId " +
            "AND deletedAt IS NULL AND superseded = 0 AND (length(id) <> 36 OR id GLOB '*[^0-9a-f-]*' " +
            "OR id NOT GLOB '????????-????-????-????-????????????')",
    )
    suspend fun legacyFavoriteKeys(sessionId: String): List<MessageFavoriteState>

    @Query(
        "SELECT s.id AS sessionId, m.id AS messageId, m.superseded, s.isAgentSession, s.folderId, " +
            "s.external_a2a_session AS externalA2aSession, s.isMiniPhone " +
            "FROM messages m JOIN sessions s ON m.sessionId = s.id " +
            "WHERE m.id = :messageId AND m.contextOnly = 0 AND m.deletedAt IS NULL AND s.deletedAt IS NULL",
    )
    suspend fun findFavoriteMessageSource(messageId: String): FavoriteMessageSourceRow?

    /**
     * Phase 8.3: 观察跨会话的全部收藏消息(收藏面板用,按 createdAt 降序)。
     *
     * 口径与本文件其它查询一致:JOIN sessions 排除软删会话、排除软删消息。
     * 此前的裸查询会把已删会话里的收藏留在列表里(用户点进去找不到会话),
     * 而且带 LIMIT 200 —— 第 201 条起静默不可见也无法取消收藏。收藏是用户主动
     * 攒下的小集合,列表由 LazyColumn 承载,不做静默截断。
     */
    @Query(
        "SELECT m.*, ((m.superseded = 1 AND s.isAgentSession = 1) OR EXISTS(" +
            "SELECT 1 FROM messages newer WHERE newer.sessionId = m.sessionId " +
            "AND newer.role = m.role AND newer.deletedAt IS NULL " +
            "AND COALESCE(newer.variantGroupId, newer.id) = COALESCE(m.variantGroupId, m.id) " +
            "AND newer.variantIndex > m.variantIndex)) AS hasNewerVersion " +
            "FROM messages m JOIN sessions s ON m.sessionId = s.id " +
            "WHERE m.favorite = 1 AND m.contextOnly = 0 AND m.deletedAt IS NULL AND s.deletedAt IS NULL " +
            "ORDER BY m.createdAt DESC, m.id DESC",
    )
    fun observeAllFavorites(): Flow<List<MessageFavoriteRow>>

    @Query(
        "SELECT m.id, m.sessionId, m.createdAt, substr(m.content, 1, 240) AS preview, " +
            "EXISTS(SELECT 1 FROM messages child WHERE child.sessionId = m.sessionId AND child.id <> m.id " +
            "AND child.deletedAt IS NULL AND (child.parentMessageId = m.id OR child.parentGroupId = m.id) " +
            "AND (child.favorite = 1 OR child.superseded = 1)) AS hasDependents " +
            "FROM messages m JOIN sessions s ON s.id = m.sessionId " +
            "WHERE m.superseded = 1 AND m.contextOnly = 0 AND m.favorite = 0 AND m.deletedAt IS NULL AND s.deletedAt IS NULL " +
            "AND s.isMiniPhone = 0 AND s.external_a2a_session = 0 AND ((s.isAgentSession = 1 " +
            "AND COALESCE(s.folderId, '') <> '$CARD_FAVORITE_SESSION_MARKER' AND s.id NOT GLOB '$LEGACY_MINI_FAVORITE_PREFIX*') OR " +
            "(s.isAgentSession = 0 AND s.folderId = '$CARD_FAVORITE_SESSION_MARKER' AND s.id GLOB '$LEGACY_MINI_FAVORITE_PREFIX?*' " +
            "AND s.assistantId = 'default' AND s.archived = 1 AND s.ignoreMemory = 1 AND s.title = '' AND s.lastMessagePreview = '' AND s.input_draft = '')) " +
            "ORDER BY m.createdAt DESC, m.id DESC",
    )
    fun observeRetainedFavorites(): Flow<List<RetainedFavorite>>

    /**
     * v1.104 U7: 设置收藏分组标签(null = 移到未分组)。
     */
    @Query("UPDATE messages SET favoriteTag = :tag WHERE id = :id AND contextOnly = 0")
    suspend fun setMessageFavoriteTag(id: String, tag: String?)

    /** 功能1: 设置消息表情回应(null = 取消回应)。 */
    @Query("UPDATE messages SET reaction = :reaction WHERE id = :id AND superseded = 0")
    suspend fun setReaction(id: String, reaction: String?)

    /**
     * v1.104 U7: 观察所有已命名的收藏分组标签(去 NULL / 去重 / 升序)。
     *
     * 供 FavoritesScreen 顶部 FilterChip 渲染"全部 / tag1 / tag2 / …"。
     * NULL(未分组)不在此结果里 — 由 UI 单独以"未分组"chip 兜底。
     */
    @Query(
        "SELECT DISTINCT m.favoriteTag FROM messages m JOIN sessions s ON m.sessionId = s.id " +
            "WHERE m.favorite = 1 AND m.contextOnly = 0 AND m.deletedAt IS NULL AND s.deletedAt IS NULL " +
            "AND m.favoriteTag IS NOT NULL ORDER BY m.favoriteTag ASC",
    )
    fun observeAllFavoriteTags(): Flow<List<String>>

    // ── v0.47: 统计页扩展(零迁移,纯查询) ──

    /** v1.0.30: ASSISTANT 消息累计内容长度（≈ token 估算基准）。 */
    @Query("SELECT COALESCE(SUM(LENGTH(content)), 0) FROM messages WHERE role = 'ASSISTANT'")
    suspend fun sumAssistantContentLength(): Long

    /**
     * 单个会话的实测用量合计（get_token_usage 的「本会话」一栏）。
     *
     * 用量流水表 usage_records 没有会话维度，会话级数字只能从 messages 上 provider 实测的
     * 用量字段求和：只数 ASSISTANT 行（usage 只挂在助手消息上）、跳过已删除行与全零行，
     * 与 usage_records 的「全零不记」口径保持一致。
     */
    @Query(
        """
        SELECT COUNT(*) AS requests,
               COALESCE(SUM(promptTokens), 0) AS promptTokens,
               COALESCE(SUM(completionTokens), 0) AS completionTokens
        FROM messages
        WHERE sessionId = :sessionId
          AND role = 'ASSISTANT'
          AND deletedAt IS NULL
          AND (COALESCE(promptTokens, 0) + COALESCE(completionTokens, 0)) > 0
        """,
    )
    suspend fun usageTotalsBySession(sessionId: String): SessionUsageAggregate

    /**
     * v0.47: 按 modelId 分组统计 ASSISTANT 消息数(环形图用)。
     *
     * 只统计 ASSISTANT 角色且 modelId 非空的消息(user/system 消息无 modelId)。
     * 用于在 ViewModel 层反查 SettingsRepository 得到模型显示名。
     */
    @Query("SELECT modelId, COUNT(*) as cnt FROM messages WHERE role = 'ASSISTANT' AND modelId IS NOT NULL GROUP BY modelId")
    suspend fun countByModel(): List<ModelCount>

    /**
     * v0.47: 按 assistantId 分组统计消息数(横向条形图用)。
     *
     * JOIN sessions 取 assistantId,按助手聚合全部消息数。
     * 用于在 ViewModel 层反查 AssistantRepository 得到助手显示名。
     */
    @Query(
        "SELECT s.assistantId as assistantId, COUNT(*) as cnt FROM messages m JOIN sessions s ON m.sessionId = s.id GROUP BY s.assistantId",
    )
    suspend fun countByAssistant(): List<AssistantCount>

    /**
     * v0.47: 按小时聚合消息数(24 根柱状图用)。
     *
     * createdAt 为毫秒时间戳,/1000 转秒后用 strftime 取本地时区小时(00-23)。
     * 缺失的小时由 ViewModel 补 0,凑成 24 元素列表。
     */
    @Query(
        "SELECT strftime('%H', createdAt/1000, 'unixepoch', 'localtime') as hour, " +
            "COUNT(*) as cnt FROM messages GROUP BY hour ORDER BY hour",
    )
    suspend fun countByHour(): List<HourCount>

    /**
     * v0.47: 取消息数最多的前 N 个会话(Top 10 列表用)。
     *
     * 按 sessionId 聚合消息数,降序取前 [n] 条。
     * 用于在 ViewModel 层反查 SessionDao 得到会话标题。
     */
    @Query("SELECT sessionId, COUNT(*) as cnt FROM messages GROUP BY sessionId ORDER BY cnt DESC LIMIT :n")
    suspend fun topSessionsByMessageCount(n: Int): List<SessionMessageCount>

    /** Limit the preview in SQL so widget updates do not load message attachments or reasoning. */
    @Query(
        "SELECT m.id AS messageId, m.sessionId, substr(m.content, 1, :previewLimit) AS preview, m.createdAt " +
            "FROM messages m JOIN sessions s ON m.sessionId = s.id " +
            "WHERE " + WIDGET_CHAT_VISIBLE + " AND " + WIDGET_CHAT_REPLY + " " +
            "ORDER BY m.createdAt DESC, m.id DESC LIMIT 1",
    )
    fun observeWidgetReply(assistantId: String, previewLimit: Int): Flow<WidgetReplyPreview?>

    @Query(
        "SELECT s.* FROM sessions s WHERE s.id = :sessionId AND " + WIDGET_CHAT_VISIBLE +
            " AND (:messageId IS NULL OR EXISTS (SELECT 1 FROM messages m " +
            "WHERE m.sessionId = s.id AND m.id = :messageId AND " + WIDGET_CHAT_REPLY + "))",
    )
    suspend fun getWidgetConversation(assistantId: String, sessionId: String, messageId: String?): SessionEntity?

    @Query("SELECT COUNT(*) FROM messages WHERE sessionId = :sessionId AND deletedAt IS NULL AND superseded = 0 AND seq <= :sequence")
    suspend fun countHomeMessagesReadThrough(sessionId: String, sequence: Long): Int

    @Query("SELECT seq FROM messages WHERE sessionId = :sessionId AND id = :messageId LIMIT 1")
    suspend fun getHomeAssistantReadSequence(sessionId: String, messageId: String): Long?

    @Query("SELECT " + HOME_REPLY_COLUMNS + HOME_REPLY_SCOPE + " AND message.seq > :afterSequence" + HOME_REPLY_ORDER)
    suspend fun getHomeAssistantRepliesAfter(
        sessionId: String, boundarySequence: Long?, afterSequence: Long, limit: Int,
    ): List<HomeAssistantReplyRow>

    @Query("SELECT " + HOME_REPLY_COLUMNS + HOME_REPLY_SCOPE +
        " AND message.createdAt >= :trackedSince AND CASE WHEN message.seq > 0 THEN 1 ELSE 0 END = 1" + HOME_REPLY_ORDER)
    suspend fun getHomeAssistantRepliesSince(
        sessionId: String, boundarySequence: Long?, trackedSince: Long, limit: Int,
    ): List<HomeAssistantReplyRow>

    @Query("SELECT message.id, message.role FROM messages AS message " +
        "WHERE message.sessionId = :sessionId AND message.seq = :sequence AND " + HOME_ASSISTANT_VISIBLE)
    suspend fun getHomeAssistantReadTargets(
        sessionId: String, boundarySequence: Long?, sequence: Long,
    ): List<HomeAssistantReadTarget>

    @Query("SELECT messageId, text FROM message_parts WHERE messageId IN (:messageIds) AND kind = 'text' " +
        "ORDER BY messageId, partIndex")
    suspend fun getHomeAssistantReplyParts(messageIds: List<String>): List<HomeAssistantReplyPart>

    @Query(
        "SELECT s.id, s.title, s.updatedAt FROM sessions s WHERE " + WIDGET_CHAT_VISIBLE +
            " ORDER BY s.updatedAt DESC, s.id DESC",
    )
    fun observeWidgetConversations(assistantId: String): Flow<List<WidgetConversationRow>>

    /** Returns true if a non-deleted message with [messageId] exists in [sessionId]. */
    @Query("SELECT EXISTS(SELECT 1 FROM messages WHERE sessionId = :sessionId AND id = :messageId AND deletedAt IS NULL AND superseded = 0)")
    suspend fun existsInSession(sessionId: String, messageId: String): Boolean
}

data class WidgetReplyPreview(val messageId: String, val sessionId: String, val preview: String, val createdAt: Long)

data class WidgetConversationRow(val id: String, val title: String, val updatedAt: Long)

/** Phase 10.3: FTS rebuild 用的轻量投影。 */
data class FtsRebuildRow(
    val id: String,
    val content: String,
)

// ── v0.47: 统计页扩展投影(零迁移,纯查询用) ──

/** v0.47: 按 modelId 分组的 ASSISTANT 消息计数(环形图用)。 */
data class ModelCount(
    val modelId: String,
    val cnt: Int,
)

/** v0.47: 按 assistantId 分组的消息计数(横向条形图用)。 */
data class AssistantCount(
    val assistantId: String,
    val cnt: Int,
)

/** v0.47: 按小时分组的消息计数(24 根柱状图用,hour 为 "00"-"23")。 */
data class HourCount(
    val hour: String,
    val cnt: Int,
)

/** v0.47: 单个会话的消息数投影(Top 10 列表用)。 */
data class SessionMessageCount(
    val sessionId: String,
    val cnt: Int,
)
