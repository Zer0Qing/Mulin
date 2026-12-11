package io.zer0.muse.data.groupchat

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import io.zer0.ai.core.ModelReference
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.data.agentbot.AssistantReaction
import io.zer0.muse.data.agentbot.BotAnnotationService
import io.zer0.muse.data.agentbot.groupReactionScope
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.knowledge.KnowledgeDocTitleRow
import io.zer0.muse.data.knowledge.KnowledgeSearchRow
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.sharing.takeCodePoints
import io.zer0.muse.data.subagent.SubagentSessionStore
import io.zer0.muse.ui.groupchat.FileAttachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.io.File
import java.util.UUID

internal data class GroupMessageContext(
    val targetIndex: Int,
    val messages: List<GroupChatMessageEntity>,
)

internal enum class GroupReplyTermination(val messageType: String) {
    TIMEOUT("partial_timeout"),
    INTERRUPTED("partial_interrupted"),
    CANCELLED("partial_cancelled"),
    ERROR("partial_error"),
}

internal fun groupPartialReplyId(
    checkpoint: GroupChatGenerationLedgerEntity,
    speakerId: String,
    inputId: String?,
): String {
    val parts = listOf(checkpoint.chatId, checkpoint.id, checkpoint.round.toString(), checkpoint.memberIndex.toString(), speakerId, inputId.orEmpty())
    val key = parts.joinToString(separator = "", prefix = "group-partial:") { "${it.length}:$it" }
    return UUID.nameUUIDFromBytes(key.toByteArray(Charsets.UTF_8)).toString()
}

internal fun advanceGroupCheckpoint(
    checkpoint: GroupChatGenerationLedgerEntity,
    completeReply: Boolean,
    timestamp: Long,
): GroupChatGenerationLedgerEntity = checkpoint.copy(
    memberIndex = checkpoint.memberIndex + 1,
    status = if (checkpoint.mode == "auto" && completeReply) GROUP_ROUND_HAS_REPLY else checkpoint.status,
    updatedAt = timestamp,
)

data class GroupMessageDeletionEntry(
    val id: String,
    val chatId: String,
    val fileAttachmentsJson: String,
)

/**
 * 群聊仓库 — 封装 DAO,暴露 Flow + suspend 方法。
 *
 * 职责:
 *  - 群聊 CRUD(createChat / deleteChat / updateChat / observeChats)
 *  - 消息发送(sendMessage)与观察(observeMessages 已 @Deprecated / getPagedMessages 分页版)
 *  - 消息分页加载(getRecentMessagesPaged 首屏 + getOlderMessages 上滑加载更多)
 *  - 最近消息读取(getRecentMessages)供 Agent 工具 / 调度器读取上下文
 *  - memberIds JSON 序列化/反序列化辅助
 *
 * 所有 DB 操作包裹在 [Dispatchers.IO] 中。
 * 跨表操作(发送消息 + 更新时间戳、删除群聊 + 级联消息)用 [MuseDb.withTransaction] 保证原子性。
 *
 * @param db Room 数据库(用于跨表事务)
 * @param groupChatDao 群聊 DAO
 * @param groupChatMessageDao 群聊消息 DAO
 * @param assistantRepository Assistant 仓库(用于反查成员名,可选)
 * @param messageImageStore v2.x 遗留收尾:消息图片统一存储(与单聊同一实例),
 *        把群聊生成图/用户图的大 base64 落盘到 filesDir/muse_images/,DB 只存 file:// 引用。
 */
class GroupChatRepository(
    private val db: MuseDb,
    private val groupChatDao: GroupChatDao,
    private val groupChatMessageDao: GroupChatMessageDao,
    private val assistantRepository: AssistantRepository,
    private val messageImageStore: MessageImageStore,
    private val context: Context,
    private val subagentSessionStore: SubagentSessionStore,
) {

    private val logTag = "GroupChatRepo"
    private val attachmentStore = GroupAttachmentStore(context.filesDir)
    private val attachmentMigrationLock = Mutex()

    companion object {
        /** v1.53-GC: 群聊消息分页 — 首屏页大小(初始加载条数)。 */
        const val INITIAL_PAGE_SIZE = 30

        /** v1.53-GC: 群聊消息分页 — 上滑加载更多页大小。 */
        const val LOAD_MORE_PAGE_SIZE = 20
    }

    /** 观察全部群聊(按 updatedAt 降序,排除已归档)。 */
    fun observeChats(): Flow<List<GroupChatEntity>> = groupChatDao.observeAll()

    fun observeListEntries(archived: Boolean): Flow<List<GroupChatListEntry>> =
        groupChatDao.observeListEntries(archived)

    /**
     * 观察指定群聊的消息(按 timestamp 升序,全量上限 200)。
     *
     * v1.53-GC: 全量观察长群聊有 OOM 风险(图片 base64 直存 DB 叠加长消息列表)。
     * 新代码改用 [getPagedMessages](首屏 Flow) + [getRecentMessagesPaged](初始加载)
     * + [getOlderMessages](上滑加载更多)分页方案。本方法保留向后兼容,不在新代码中使用。
     */
    @Deprecated(
        "全量观察长群聊有 OOM 风险,改用 getPagedMessages / getRecentMessagesPaged + getOlderMessages 分页加载。",
        ReplaceWith("getPagedMessages(chatId)"),
    )
    fun observeMessages(chatId: String): Flow<List<GroupChatMessageEntity>> =
        groupChatMessageDao.observeMessages(chatId).onStart { migrateInlineAttachments(chatId) }
            .map { list -> list.map(::hydrateMessage) }.flowOn(Dispatchers.IO)

    /**
     * v1.53-GC: 观察指定群聊最近 initialPageSize 条消息(按 timestamp 升序,Flow 实时更新)。
     *
     * 替代全量 [observeMessages]:聊天界面首屏只观察最近一页,新消息到达时 Flow 自动重发,
     * ViewModel 据此增量追加到已加载列表(已加载的更早历史保留不动)。
     *
     * @param chatId 群聊 id
     * @param initialPageSize 首屏页大小,默认 [INITIAL_PAGE_SIZE]
     */
    fun getPagedMessages(chatId: String, initialPageSize: Int = INITIAL_PAGE_SIZE): Flow<List<GroupChatMessageEntity>> =
        groupChatMessageDao.observeRecentMessages(chatId, initialPageSize)
            .onStart { migrateInlineAttachments(chatId) }
            .map { list -> list.map(::hydrateMessage) }
            .flowOn(Dispatchers.IO)

    /**
     * v1.53-GC: 分页初始加载 — 取指定群聊最近 limit 条消息(按 timestamp 升序)。
     *
     * DAO 返回降序(最新在前),这里 reversed() 转为升序,便于直接渲染。
     * 用于 ViewModel 首屏加载,避免一次性加载全部消息导致卡顿/OOM。
     *
     * @param chatId 群聊 id
     * @param limit 页大小,默认 [INITIAL_PAGE_SIZE]
     * @return 消息列表(按时间升序)
     */
    suspend fun getRecentMessagesPaged(chatId: String, limit: Int = INITIAL_PAGE_SIZE): List<GroupChatMessageEntity> =
        withContext(Dispatchers.IO) {
            migrateInlineAttachments(chatId)
            groupChatMessageDao.getRecentMessages(chatId, limit).map(::hydrateMessage).reversed()
        }

    /**
     * v1.53-GC: 分页加载更多 — 取早于锚点(beforeTimestamp, beforeId)的 limit 条消息(按 timestamp 升序)。
     *
     * 用于上滑加载更多:以当前列表最早一条消息的 (timestamp, id) 为双锚点,取更早的历史。
     * DAO 返回降序(最新在前),这里 reversed() 转为升序,可直接前置拼接到现有列表。
     * 双锚点(timestamp + id)避免同毫秒消息被漏取或重复。
     *
     * @param chatId 群聊 id
     * @param beforeTimestamp 锚点时间戳(当前列表最早一条的 timestamp)
     * @param beforeId 锚点消息 id(当前列表最早一条的 id,同毫秒去重用)
     * @param limit 页大小,默认 [LOAD_MORE_PAGE_SIZE]
     * @return 消息列表(按时间升序),空列表表示已无更早历史
     */
    suspend fun getOlderMessages(
        chatId: String,
        beforeTimestamp: Long,
        beforeId: String,
        limit: Int = LOAD_MORE_PAGE_SIZE,
    ): List<GroupChatMessageEntity> = withContext(Dispatchers.IO) {
        migrateInlineAttachments(chatId)
        groupChatMessageDao.getOlderMessages(chatId, beforeTimestamp, beforeId, limit)
            .map(::hydrateMessage)
            .reversed()
    }

    /** 观察指定群聊的元数据(用于详情页标题刷新)。 */
    fun observeChat(id: String): Flow<GroupChatEntity?> = groupChatDao.observeById(id)

    internal fun observeAssistantReactions(chatId: String) =
        db.botAnnotationDao().observeActiveBySession(groupReactionScope(chatId))

    internal suspend fun recordRoundReaction(
        checkpoint: GroupChatGenerationLedgerEntity,
        reaction: AssistantReaction,
        generation: Long,
    ): Boolean = db.withTransaction {
        if (groupMutationBlocked(generation) ||
            groupRoundInputId(checkpoint.id) != reaction.messageId ||
            db.groupChatGenerationLedgerDao().getById(checkpoint.id) != checkpoint ||
            parseMemberIds(checkpoint.memberIdsJson).getOrNull(checkpoint.memberIndex) != reaction.assistantId
        ) return@withTransaction false
        val chat = groupChatDao.getById(checkpoint.chatId) ?: return@withTransaction false
        if (!canSpeakInDiscussion(chat, reaction.assistantId)) return@withTransaction false
        val target = groupChatMessageDao.getInGroup(chat.id, reaction.messageId) ?: return@withTransaction false
        if (target.senderType != "user" || target.whisperTargetId != null ||
            BotAnnotationService.hashOf(target.body) != reaction.contentHash
        ) return@withTransaction false
        db.botAnnotationDao().upsert(reaction.toAnnotation(groupReactionScope(chat.id)))
        check(!groupMutationBlocked(generation))
        true
    }

    /** 按 id 取单个群聊(一次性)。 */
    suspend fun getChat(id: String): GroupChatEntity? = withContext(Dispatchers.IO) {
        groupChatDao.getById(id)
    }

    internal suspend fun canSpeakInDiscussion(chatId: String, memberId: String): Boolean =
        db.withTransaction {
            val chat = groupChatDao.getById(chatId) ?: return@withTransaction false
            canSpeakInDiscussion(chat, memberId)
        }

    private suspend fun canSpeakInDiscussion(chat: GroupChatEntity, memberId: String): Boolean =
        memberId in parseMemberIds(chat) && memberId !in parseObserverIds(chat) &&
            db.assistantDao().getEligibleGroupMemberIds(listOf(memberId)).isNotEmpty()

    internal suspend fun hasDiscussionSpeakers(chat: GroupChatEntity): Boolean =
        groupSpeakingMemberIds(parseMemberIds(chat), parseObserverIds(chat)).chunked(500)
            .any { db.assistantDao().getEligibleGroupMemberIds(it).isNotEmpty() }

    internal suspend fun ownsTeamWorkflow(
        checkpoint: GroupChatGenerationLedgerEntity,
        teamId: String,
        members: List<String>,
    ): Boolean = db.withTransaction {
        val chat = groupChatDao.getById(checkpoint.chatId) ?: return@withTransaction false
        db.groupChatGenerationLedgerDao().getById(checkpoint.id) == checkpoint &&
            teamCanSpeak(chat, teamId, members)
    }

    private suspend fun teamCanSpeak(chat: GroupChatEntity, teamId: String, members: List<String>): Boolean =
        chat.teamId == teamId && members.isNotEmpty() && members.all { canSpeakInDiscussion(chat, it) }

    internal suspend fun getReplySources(
        chatId: String,
        ids: List<String>,
        hydrateImages: Boolean = false,
    ): List<GroupChatMessageEntity> = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext emptyList()
        migrateInlineAttachments(chatId)
        val sources = ids.distinct().chunked(500).flatMap { groupChatMessageDao.getPublicMessages(chatId, it) }
        if (hydrateImages) sources.map { hydrateMessage(it, keepMissingImages = true) } else sources
    }

    internal suspend fun readMessageInGroup(chatId: String, id: String): GroupChatMessageEntity? {
        migrateInlineAttachments(chatId)
        return groupChatMessageDao.getInGroup(chatId, id)
    }

    internal suspend fun readRevisionSource(chatId: String, id: String): GroupChatRevisionSource? =
        groupChatMessageDao.getRevisionSource(chatId, id)

    internal suspend fun readRevisionHistory(chatId: String, source: GroupChatRevisionSource, limit: Int): List<GroupChatRevisionLine> =
        groupChatMessageDao.getRevisionHistory(chatId, source.timestamp, source.id, limit).reversed()

    internal suspend fun visibleKnowledgeDocuments(ids: List<String>): List<KnowledgeDocTitleRow> =
        ids.distinct().chunked(500).flatMap { db.knowledgeDocDao().getVisibleDocumentTitles(it) }

    internal suspend fun knowledgeExcerpts(ids: List<String>): List<KnowledgeSearchRow> {
        val limited = ids.take(3)
        val documents = db.knowledgeDocDao().getVisibleDocumentExcerpts(limited).associateBy(KnowledgeSearchRow::id)
        return limited.mapNotNull(documents::get)
    }

    internal suspend fun readMessageContext(chatId: String, id: String): GroupMessageContext? {
        migrateInlineAttachments(chatId)
        return db.withTransaction {
            val target = groupChatMessageDao.getInGroup(chatId, id) ?: return@withTransaction null
            val before = groupChatMessageDao.getOlderMessages(chatId, target.timestamp, id, 12).reversed()
            val after = groupChatMessageDao.getNewerMessages(chatId, target.timestamp, id, 12)
            GroupMessageContext(before.size, before + target + after)
        }
    }

    internal suspend fun importAttachment(chatId: String, uri: Uri, checkRecipient: () -> Unit): FileAttachment =
        attachmentStore.importDocument(chatId, uri, context, checkRecipient)

    internal suspend fun removeDraftAttachment(chatId: String, attachment: FileAttachment) = withContext(Dispatchers.IO) {
        attachmentStore.delete(chatId, attachment.storageId)
    }

    internal suspend fun readAttachment(chatId: String, messageId: String, index: Int): Pair<FileAttachment, File>? =
        withContext(Dispatchers.IO) {
            migrateInlineAttachments(chatId)
            val message = groupChatMessageDao.getById(messageId)?.takeIf { it.chatId == chatId } ?: return@withContext null
            val attachment = decodeGroupAttachments(message.fileAttachmentsJson).getOrNull(index) ?: return@withContext null
            val file = attachmentStore.resolve(chatId, attachment) ?: return@withContext null
            attachment to file
        }

    internal suspend fun migrateAttachmentsForBackup() {
        groupChatMessageDao.getGroupsWithInlineAttachments().forEach { migrateInlineAttachments(it) }
    }

    private suspend fun migrateInlineAttachments(chatId: String) {
        if (ProcessWriteGate.restoring) return
        attachmentMigrationLock.withLock {
            for (messageId in groupChatMessageDao.getInlineAttachmentMessageIds(chatId)) {
                resultOf {
                    db.withTransaction {
                        if (ProcessWriteGate.restoring) return@withTransaction
                        val json = LegacyGroupAttachmentInputStream(db, chatId, messageId).use { input ->
                            attachmentStore.migrateInlineAttachments(chatId, messageId, input)
                        }
                        groupChatMessageDao.updateAttachments(chatId, messageId, json)
                    }
                }.onError { _, error -> Logger.w(logTag, "Could not move inline group attachments to files", error) }
            }
        }
    }

    /**
     * 创建群聊。
     *
     * @param name 群聊名称
     * @param memberIds 成员 assistantId 列表
     * @param teamId 可选关联团队 id
     * @return 新创建的群聊 id
     */
    suspend fun createChat(
        name: String,
        memberIds: List<String>,
        teamId: String? = null,
        discussionMode: String = "round_robin",
        replyLengthMode: String = "standard",
        creationId: String = UUID.randomUUID().toString(),
    ): String = withContext(Dispatchers.IO) {
        check(!ProcessWriteGate.restoring) { "Group creation is blocked during restore" }
        val normalizedName = name.trim()
        require(normalizedName.isNotEmpty())
        val members = groupSpeakingMemberIds(memberIds, emptySet())
        require(members.size >= groupDiscussionMinimumMembers(discussionMode))
        db.withTransaction {
            check(!ProcessWriteGate.restoring) { "Group creation is blocked during restore" }
            // 页面重建后重试仍使用原编号，已写入的群聊直接打开。
            if (groupChatDao.getById(creationId) == null) {
                val now = System.currentTimeMillis()
                groupChatDao.upsert(
                    GroupChatEntity(
                        id = creationId,
                        name = normalizedName,
                        memberIdsJson = serializeMemberIds(members),
                        teamId = teamId,
                        discussionMode = discussionMode,
                        replyLengthMode = replyLengthMode,
                        hostId = members.firstOrNull(),
                        createdAt = now,
                        updatedAt = now,
                    ),
                )
            }
            creationId
        }
    }

    /**
     * 更新群聊信息(名称/描述/成员/讨论模式)。
     *
     * @param chatId 群聊 id
     * @param name 新名称(null 表示不更新)
     * @param description 新描述(null 表示不更新)
     * @param memberIds 新成员列表(null 表示不更新)
     * @param discussionMode 讨论模式(null 表示不更新)
     * @param autoMaxRounds Auto 模式最大轮数(null 表示不更新)
     * @param hostId 主持人 AI id(null 表示不更新;传 "" 清空)
     * @param replyLengthMode 发言长度档位(brief/standard/detailed,null 表示不更新)
     * @param observerIds 观察者成员 id 列表(不参与默认轮转发言,null 表示不更新)
     */
    suspend fun updateChat(
        chatId: String,
        name: String? = null,
        description: String? = null,
        memberIds: List<String>? = null,
        discussionMode: String? = null,
        autoMaxRounds: Int? = null,
        hostId: String? = null,
        replyLengthMode: String? = null,
        observerIds: List<String>? = null,
        expectedWriteGeneration: Long = ProcessWriteGate.generation,
    ): Boolean = withContext(Dispatchers.IO) {
        db.withTransaction {
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != expectedWriteGeneration) {
                return@withTransaction false
            }
            val existing = groupChatDao.getById(chatId) ?: return@withTransaction false
            val previousMembers = parseMemberIds(existing)
            val previousObservers = parseObserverIds(existing)
            val members = (memberIds ?: previousMembers).distinct()
            val observers = (observerIds ?: previousObservers).distinct().filter { it in members }
            val mode = discussionMode ?: existing.discussionMode
            val candidateHost = (hostId ?: existing.hostId)?.takeUnless { it.isBlank() }
            val trimmedName = name?.trim() ?: existing.name
            if (trimmedName.isBlank()) return@withTransaction false

            val discussionChanged = members != previousMembers.distinct() ||
                observers.toSet() != previousObservers.toSet() ||
                mode != existing.discussionMode || candidateHost != existing.hostId
            if (discussionChanged) {
                val eligibleIds = members.chunked(500).flatMap { db.assistantDao().getEligibleGroupMemberIds(it) }.toSet()
                if (members.any { it !in previousMembers && it !in eligibleIds }) return@withTransaction false
                val speakers = groupSpeakingMemberIds(members.filter { it in eligibleIds }, observers)
                if (speakers.size < groupDiscussionMinimumMembers(mode) ||
                    (mode == "host" && candidateHost !in speakers)
                ) return@withTransaction false
            }
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != expectedWriteGeneration) {
                return@withTransaction false
            }
            groupChatDao.upsert(
                existing.copy(
                    name = trimmedName,
                    description = description ?: existing.description,
                    memberIdsJson = serializeMemberIds(members),
                    discussionMode = mode,
                    autoMaxRounds = autoMaxRounds ?: existing.autoMaxRounds,
                    hostId = candidateHost?.takeIf { !discussionChanged || (it in members && it !in observers) },
                    replyLengthMode = replyLengthMode ?: existing.replyLengthMode,
                    observerIdsJson = serializeObserverIds(observers),
                    updatedAt = System.currentTimeMillis(),
                ),
            )
            true
        }
    }

    /**
     * 发送消息到群聊。
     *
     * @param chatId 群聊 id
     * @param senderType 发送者类型: "user" / "assistant"
     * @param senderId 发送者 id(userId 或 assistantId)
     * @param senderName 发送者显示名(缓存)
     * @param body 消息正文
     * @param imageBase64Json 图片附件 base64 列表(JSON 字符串,默认 "[]")
     * @param mood Agent 情绪(可选)
     * @param reasoning Agent 思考过程(可选)
     * @param videoFileUri v2.x 遗留收尾:generate_video 生成的视频地址(assistant 消息,默认 null)
     * @return 新消息 id;群聊不存在时返回 null(未落库,调用方需处理)
     */
    suspend fun sendMessage(
        chatId: String,
        senderType: String,
        senderId: String,
        senderName: String,
        body: String,
        imageBase64Json: String = "[]",
        fileAttachmentsJson: String = "[]",
        mood: String? = null,
        reasoning: String? = null,
        reasoningDurationMs: Long? = null,
        whisperTargetId: String? = null,
        replyToId: String? = null,
        messageType: String = "normal",
        videoFileUri: String? = null,
        messageId: String? = null,
        expectedWriteGeneration: Long? = null,
        sourceAttachments: List<FileAttachment> = emptyList(),
        expectedWhisperMemberId: String? = null,
        revisionSource: GroupChatRevisionSource? = null,
        expectedPublicSpeakerId: String? = null,
        roundCheckpoint: GroupRoundCheckpointWrite? = null,
        reasoningReceiptJson: String? = null,
    ): String? = withContext(Dispatchers.IO) {
        if ((revisionSource != null || roundCheckpoint != null) && expectedWriteGeneration == null) return@withContext null
        if (expectedWriteGeneration != null &&
            (ProcessWriteGate.restoring || ProcessWriteGate.generation != expectedWriteGeneration)
        ) return@withContext null
        if (sourceAttachments.any { it.knowledgeDocumentId == null && attachmentStore.resolve(chatId, it) == null }) {
            return@withContext null
        }
        val knowledgeIds = sourceAttachments.mapNotNull(FileAttachment::knowledgeDocumentId).distinct()
        val msgId = messageId ?: UUID.randomUUID().toString()
        // v2.x 遗留收尾: 图片附件落盘 — 长 base64 经 MessageImageStore 写 filesDir/muse_images/,
        // DB 只存 file:// 引用(与单聊 SessionRepository 同一策略),避免群聊消息行存 MB 级 base64。
        // 在事务外先完成文件写,避免文件 IO 包在 DB 事务里。
        val persistableImageJson = runCatching {
            val images = AppJson.decodeFromString(ListSerializer(String.serializer()), imageBase64Json)
            if (images.isEmpty()) {
                imageBase64Json
            } else {
                AppJson.encodeToString(
                    ListSerializer(String.serializer()),
                    messageImageStore.toPersistable(msgId, images),
                )
            }
        }.getOrElse { imageBase64Json }
        // H-GC2: 插入消息 + 更新会话时间戳必须原子,避免崩溃后消息已写但时间戳未更新
        // 审计修复 (5.2): 群聊不存在时返回 null,不再返回悬空 msgId(调用方以为发成功
        // 实际没落库,后续引用该 id 全部失效)。
        val saved = db.withTransaction {
            if (expectedWriteGeneration != null &&
                (ProcessWriteGate.restoring || ProcessWriteGate.generation != expectedWriteGeneration)
            ) return@withTransaction false
            // M6: 校验群聊存在,防止孤儿消息(在事务内检查防止竞态)
            val chat = groupChatDao.getById(chatId) ?: return@withTransaction false
            if (knowledgeIds.isNotEmpty() && visibleKnowledgeDocuments(knowledgeIds).size != knowledgeIds.size) {
                return@withTransaction false
            }
            if (expectedPublicSpeakerId != null && !canSpeakInDiscussion(chat, expectedPublicSpeakerId)) {
                return@withTransaction false
            }
            val expectedMemberId = revisionSource?.senderId ?: expectedWhisperMemberId
            if (expectedMemberId != null) {
                val member = db.assistantDao().getById(expectedMemberId)
                if (expectedMemberId !in parseMemberIds(chat) || member?.enabled != true || !member.allowGroupChat) {
                    return@withTransaction false
                }
            }
            val partialReply = roundCheckpoint is GroupRoundCheckpointWrite.Advance &&
                GroupReplyTermination.entries.any { it.messageType == messageType }
            if (messageId != null) {
                val existing = groupChatMessageDao.getById(messageId)
                if (existing != null) {
                    return@withTransaction existing.chatId == chatId && existing.senderId == senderId &&
                        existing.senderType == senderType && existing.whisperTargetId == whisperTargetId &&
                        (partialReply || existing.replyToId == replyToId) &&
                        existing.body == body && existing.messageType == messageType
                }
            }
            if (revisionSource != null) {
                if (senderId != revisionSource.senderId || senderType != "assistant" || replyToId != revisionSource.id ||
                    messageType != "normal" || whisperTargetId != null ||
                    groupChatMessageDao.getRevisionSource(chatId, revisionSource.id) != revisionSource
                ) return@withTransaction false
            }
            val publicReplyToId = if (
                revisionSource == null && replyToId != null &&
                groupChatMessageDao.getPublicMessages(chatId, listOf(replyToId)).isEmpty()
            ) {
                if (!partialReply) return@withTransaction false
                null // The source may have been deleted while the member was still streaming.
            } else {
                replyToId
            }
            val checkpoints = db.groupChatGenerationLedgerDao()
            when (roundCheckpoint) {
                is GroupRoundCheckpointWrite.Start -> {
                    if (senderType != "user" || roundCheckpoint.checkpoint.chatId != chatId) return@withTransaction false
                }
                is GroupRoundCheckpointWrite.Advance -> {
                    val checkpoint = roundCheckpoint.checkpoint
                    if (senderType != "assistant" || expectedPublicSpeakerId != senderId || checkpoint.chatId != chatId ||
                        (messageType != "normal" && !partialReply) ||
                        parseMemberIds(checkpoint.memberIdsJson).getOrNull(checkpoint.memberIndex) != senderId ||
                        checkpoints.getById(checkpoint.id) != checkpoint
                    ) return@withTransaction false
                }
                is GroupRoundCheckpointWrite.FinishTeam -> {
                    val checkpoint = roundCheckpoint.checkpoint
                    if (checkpoint.chatId != chatId || checkpoints.getById(checkpoint.id) != checkpoint ||
                        (senderType != "system" && (senderType != "assistant" || checkpoint.mode != GROUP_TEAM_WORKFLOW_MODE))
                    ) return@withTransaction false
                    val teamId = roundCheckpoint.requiredTeamId
                    if (teamId != null && !teamCanSpeak(chat, teamId, roundCheckpoint.requiredMembers)) {
                        return@withTransaction false
                    }
                }
                null -> Unit
            }
            val timestamp = System.currentTimeMillis()
            groupChatMessageDao.upsert(
                GroupChatMessageEntity(
                    id = msgId,
                    chatId = chatId,
                    senderType = senderType,
                    senderId = senderId,
                    senderName = senderName,
                    body = body,
                    imageBase64Json = persistableImageJson,
                    videoFileUri = videoFileUri,
                    fileAttachmentsJson = fileAttachmentsJson,
                    timestamp = timestamp,
                    mood = mood,
                    reasoning = reasoning,
                    reasoningDurationMs = reasoningDurationMs,
                    reasoningReceiptJson = reasoningReceiptJson,
                    whisperTargetId = whisperTargetId,
                    replyToId = publicReplyToId,
                    messageType = messageType,
                ),
            )
            groupChatDao.recordMessage(chatId, publicPreview(chatId), timestamp)
            when (roundCheckpoint) {
                is GroupRoundCheckpointWrite.Start -> {
                    checkpoints.deleteByChatId(chatId)
                    checkpoints.upsert(roundCheckpoint.checkpoint.copy(createdAt = timestamp, updatedAt = timestamp))
                }
                is GroupRoundCheckpointWrite.Advance -> {
                    checkpoints.upsert(advanceGroupCheckpoint(roundCheckpoint.checkpoint, messageType == "normal", timestamp))
                }
                is GroupRoundCheckpointWrite.FinishTeam -> checkpoints.deleteById(roundCheckpoint.checkpoint.id)
                null -> Unit
            }
            if ((revisionSource != null || knowledgeIds.isNotEmpty() || roundCheckpoint != null) && expectedWriteGeneration != null) {
                check(!groupMutationBlocked(expectedWriteGeneration)) { "Group message crossed a restore" }
            }
            true
        }
        if (saved) msgId else null
    }

    suspend fun deleteChat(chatId: String, expectedGeneration: Long = ProcessWriteGate.generation): Boolean =
        withContext(Dispatchers.IO) {
            if (groupMutationBlocked(expectedGeneration)) return@withContext false
            migrateInlineAttachments(chatId)
            val removed = db.withTransaction {
                if (groupMutationBlocked(expectedGeneration)) return@withTransaction null
                val messages = groupChatMessageDao.getDeletionEntriesInGroup(chatId)
                val threads = db.subagentThreadDao()
                val parentSession = "agent_phone:$chatId"
                val whisperPrefix = "whisper:$chatId:"
                val whisperIds = threads.listThreadIdsWithPrefix(parentSession, whisperPrefix)

                groupChatMessageDao.deleteByChat(chatId)
                db.botAnnotationDao().deleteBySession(groupReactionScope(chatId))
                db.groupChatMemoryDao().deleteByGroupChat(chatId)
                threads.deleteThreadsWithPrefix(parentSession, whisperPrefix)
                groupChatDao.deleteById(chatId)
                check(!groupMutationBlocked(expectedGeneration)) { "Group deletion crossed a restore" }
                messages to whisperIds
            } ?: return@withContext false
            val (messages, whisperIds) = removed
            cleanDeletedMessages(chatId, messages, expectedGeneration)
            whisperIds.forEach { threadId ->
                if (!groupMutationBlocked(expectedGeneration)) {
                    subagentSessionStore.delete(threadId)
                        .onError { _, error -> Logger.w(logTag, "Could not remove group whisper history", error) }
                }
            }
            true
        }

    suspend fun deleteMessage(messageId: String): Boolean = withContext(Dispatchers.IO) {
        val generation = ProcessWriteGate.generation
        if (groupMutationBlocked(generation)) return@withContext false
        val owner = groupChatMessageDao.getChatIdForMessage(messageId) ?: return@withContext true
        deleteMessages(owner, setOf(messageId), generation)
    }

    internal suspend fun deleteMessages(chatId: String, ids: Set<String>, expectedGeneration: Long): Boolean =
        withContext(Dispatchers.IO) {
            if (ids.isEmpty() || groupMutationBlocked(expectedGeneration)) return@withContext false
            migrateInlineAttachments(chatId)
            val removed = db.withTransaction {
                if (groupMutationBlocked(expectedGeneration)) return@withTransaction null
                val pages = ids.chunked(500)
                val entries = pages.flatMap { groupChatMessageDao.getDeletionEntries(it) }
                if (entries.any { it.chatId != chatId }) return@withTransaction null
                if (entries.isNotEmpty()) {
                    pages.forEach {
                        groupChatMessageDao.deleteInGroup(chatId, it)
                        db.botAnnotationDao().deleteForMessages(groupReactionScope(chatId), it)
                    }
                    groupChatDao.refreshMessageMetadata(
                        id = chatId,
                        preview = publicPreview(chatId),
                        count = groupChatMessageDao.countByChat(chatId),
                        timestamp = groupChatMessageDao.getLastActivityAt(chatId) ?: 0L,
                    )
                }
                check(!groupMutationBlocked(expectedGeneration)) { "Message deletion crossed a restore" }
                entries
            } ?: return@withContext false
            cleanDeletedMessages(chatId, removed, expectedGeneration)
            true
        }

    internal suspend fun clearMemory(chatId: String, expectedGeneration: Long): Boolean =
        io.zer0.memory.runtime.ConversationMemoryAuthorization.changeSession(chatId) {
            withContext(Dispatchers.IO) {
                db.withTransaction {
                    if (groupMutationBlocked(expectedGeneration) || groupChatDao.getById(chatId) == null) return@withTransaction false
                    db.groupChatMemoryDao().deleteByGroupChat(chatId)
                    check(!groupMutationBlocked(expectedGeneration)) { "Group memory clear crossed a restore" }
                    true
                }
            }
        }

    internal suspend fun setMemoryEnabled(chatId: String, enabled: Boolean, generation: Long): Boolean =
        io.zer0.memory.runtime.ConversationMemoryAuthorization.changeSession(chatId) {
            updateGroupContext(chatId, generation) { it.copy(ignoreMemory = !enabled) }
        }

    private fun groupMutationBlocked(generation: Long): Boolean =
        ProcessWriteGate.restoring || ProcessWriteGate.generation != generation

    private suspend fun cleanDeletedMessages(chatId: String, removed: List<GroupMessageDeletionEntry>, generation: Long) {
        if (removed.isEmpty() || groupMutationBlocked(generation)) return
        resultOf {
            val attachments = removed.flatMap { decodeGroupAttachments(it.fileAttachmentsJson) }
                .mapNotNull { it.storageId }
                .distinct()
            attachments.forEach { id ->
                if (!groupMutationBlocked(generation) && !groupChatMessageDao.referencesAttachment(chatId, "\"$id\"")) {
                    attachmentStore.delete(chatId, id)
                }
            }

            val paths = messageImageStore.storedFilePathsForMessages(removed.mapTo(HashSet()) { it.id })
            if (paths.isNotEmpty()) {
                val groupReferences = groupChatMessageDao.getImageFileReferences()
                val chatReferences = db.messageDao().getMessageImageFileReferences()
                val serializer = ListSerializer(String.serializer())
                val retained = (groupReferences + chatReferences).flatMapTo(HashSet()) { json ->
                    AppJson.decodeFromString(serializer, json)
                }
                if (!groupMutationBlocked(generation)) {
                    messageImageStore.deleteSnapshotFilesNotReferenced(paths, retained)
                }
            }
        }.onError { _, error -> Logger.w(logTag, "Could not clean up deleted group attachments", error) }
    }

    private suspend fun publicPreview(chatId: String): String =
        groupChatMessageDao.getLatestPublicBodySnippet(chatId)?.ifBlank { "…" }.orEmpty()

    internal suspend fun setMemberModel(chatId: String, assistantId: String, route: ModelReference?, generation: Long): Boolean =
        withContext(Dispatchers.IO) {
            db.withTransaction {
                if (groupMutationBlocked(generation)) return@withTransaction false
                val chat = groupChatDao.getById(chatId) ?: return@withTransaction false
                if (assistantId !in parseMemberIds(chat)) return@withTransaction false
                val saved = db.assistantDao().setGroupMemberModel(assistantId, route?.providerId, route?.modelId) == 1
                check(!groupMutationBlocked(generation)) { "Group member model crossed a restore" }
                saved
            }
        }

    internal suspend fun setPinned(chatId: String, pinned: Boolean, generation: Long): Boolean =
        withContext(Dispatchers.IO) {
            if (groupMutationBlocked(generation)) return@withContext false
            db.withTransaction {
                if (groupMutationBlocked(generation)) return@withTransaction false
                val saved = groupChatDao.setPinned(chatId, pinned) == 1
                check(!groupMutationBlocked(generation)) { "Group pin crossed a restore" }
                saved
            }
        }

    /**
     * v2.x: 切换群聊归档状态。
     *
     * @param chatId 群聊 id
     * @param archived 是否归档
     */
    internal suspend fun setArchived(
        chatId: String,
        archived: Boolean,
        generation: Long = ProcessWriteGate.generation,
    ): GroupArchiveResult = withContext(Dispatchers.IO) {
        if (groupMutationBlocked(generation)) return@withContext GroupArchiveResult.FAILED
        db.withTransaction {
            if (groupMutationBlocked(generation)) return@withTransaction GroupArchiveResult.FAILED
            val existing = groupChatDao.getById(chatId) ?: return@withTransaction GroupArchiveResult.FAILED
            if (existing.isArchived == archived) return@withTransaction GroupArchiveResult.UNCHANGED
            groupChatDao.setArchived(chatId, archived)
            check(!groupMutationBlocked(generation)) { "Group archive crossed a restore" }
            GroupArchiveResult.CHANGED
        }
    }

    /**
     * 取指定群聊的最近 N 条消息(按 timestamp 升序返回,供 Agent 读取上下文)。
     *
     * @param chatId 群聊 id
     * @param limit 条数上限,默认 20
     * @return 消息列表(按时间升序)
     */
    suspend fun getRecentMessages(chatId: String, limit: Int = 20): List<GroupChatMessageEntity> = withContext(Dispatchers.IO) {
        migrateInlineAttachments(chatId)
        // DAO 按 DESC 取最近 N 条,反转后按升序返回(便于顺序阅读)
        groupChatMessageDao.getRecentMessages(chatId, limit).map(::hydrateMessage).reversed()
    }

    suspend fun getRecentPublicMessages(
        chatId: String,
        limit: Int,
        keepMissingImages: Boolean = false,
    ): List<GroupChatMessageEntity> =
        withContext(Dispatchers.IO) {
            migrateInlineAttachments(chatId)
            groupChatMessageDao.getRecentPublicMessages(chatId, limit)
                .map { hydrateMessage(it, keepMissingImages) }.reversed()
        }

    /** v1.0.72: 群聊内搜索消息(关键词匹配正文,按时间倒序)。 */
    suspend fun searchMessages(chatId: String, query: String, limit: Int = 100): List<GroupChatMessageEntity> =
        withContext(Dispatchers.IO) {
            if (query.isBlank()) return@withContext emptyList()
            migrateInlineAttachments(chatId)
            groupChatMessageDao.searchMessages(chatId, query.trim(), limit).map(::hydrateMessage)
        }

    /** 统计指定群聊的消息数。 */
    suspend fun countMessages(chatId: String): Int = withContext(Dispatchers.IO) {
        groupChatDao.countMessages(chatId)
    }

    // ── memberIds JSON 序列化辅助 ──

    /**
     * v2.x 遗留收尾:把 DB 中的图片附件字段(file:// 引用或旧 base64)归一为渲染/上下文所需形式。
     *
     * 写入侧经 [MessageImageStore.toPersistable] 把长 base64 落盘为 file:// 路径(DB 只存引用),
     * 读取侧把 file:// 还原为 base64(补 data:image/png;base64, 前缀,与群聊渲染器
     * MessageImageGrid/SmartImage 的预期一致);http(s)/已是 data URI 的值原样保留。
     * 与单聊 [io.zer0.muse.data.session.SessionRepository] 的 imageBase64List 归一同一策略。
     */
    private fun hydrateMessage(message: GroupChatMessageEntity): GroupChatMessageEntity = hydrateMessage(message, false)

    private fun hydrateMessage(message: GroupChatMessageEntity, keepMissingImages: Boolean): GroupChatMessageEntity {
        val json = message.imageBase64Json
        if (json.isBlank() || json == "[]") return message
        val raw = resultOf {
            AppJson.decodeFromString(ListSerializer(String.serializer()), json)
        }.getOrNull() ?: return message
        if (raw.isEmpty()) return message
        val hydrated = messageImageStore.toBase64List(raw).mapNotNull { value ->
            when {
                value.isBlank() -> value.takeIf { keepMissingImages }
                value.startsWith("data:") || value.startsWith("http://") ||
                    value.startsWith("https://") || value.startsWith("file:") ||
                    value.startsWith("/") -> value
                else -> "data:image/png;base64,$value"
            }
        }
        return message.copy(
            imageBase64Json = AppJson.encodeToString(ListSerializer(String.serializer()), hydrated),
        )
    }

    /** 把 memberIds 列表序列化为 JSON 字符串。 */
    fun serializeMemberIds(memberIds: List<String>): String {
        return AppJson.encodeToString(ListSerializer(String.serializer()), memberIds)
    }

    /** 把 memberIdsJson 反序列化为列表。 */
    fun parseMemberIds(chat: GroupChatEntity): List<String> = parseMemberIds(chat.memberIdsJson)

    fun parseMemberIds(memberIdsJson: String): List<String> {
        if (memberIdsJson.isBlank() || memberIdsJson == "[]") return emptyList()
        // L3: 用 resultOf 替代 runCatching,避免吞异常
        return resultOf {
            AppJson.decodeFromString(ListSerializer(String.serializer()), memberIdsJson)
        }.getOrNull() ?: emptyList()
    }
    // ── B5-02: 群聊生成账本(进程被杀后按断点重放) ──

    internal suspend fun upsertGenerationLedger(entity: GroupChatGenerationLedgerEntity, writeGeneration: Long) =
        editGenerationLedger(writeGeneration) { it.upsert(entity) }

    internal suspend fun startTeamRetry(
        checkpoint: GroupChatGenerationLedgerEntity,
        inputMessageId: String,
        outcomeMessageId: String,
        writeGeneration: Long,
    ): Boolean = db.withTransaction {
        if (groupMutationBlocked(writeGeneration)) return@withTransaction false
        val messages = groupChatMessageDao.getPublicMessages(
            checkpoint.chatId, listOf(inputMessageId, outcomeMessageId),
        ).associateBy { it.id }
        if (messages[inputMessageId]?.senderType != "user" ||
            messages[outcomeMessageId]?.replyToId != inputMessageId
        ) return@withTransaction false
        val dao = db.groupChatGenerationLedgerDao()
        if (dao.getPending().any { it.chatId == checkpoint.chatId }) return@withTransaction false
        dao.upsert(checkpoint)
        check(!groupMutationBlocked(writeGeneration)) { "Group team retry crossed a restore" }
        true
    }

    internal suspend fun claimTeamWorkflow(
        checkpoint: GroupChatGenerationLedgerEntity,
        writeGeneration: Long,
    ): GroupChatGenerationLedgerEntity? = db.withTransaction {
        if (groupMutationBlocked(writeGeneration) || checkpoint.mode != GROUP_TEAM_WORKFLOW_MODE ||
            checkpoint.status != GROUP_TEAM_WORKFLOW_QUEUED
        ) return@withTransaction null
        val dao = db.groupChatGenerationLedgerDao()
        if (dao.getById(checkpoint.id) != checkpoint) return@withTransaction null
        val started = checkpoint.copy(status = "running", updatedAt = System.currentTimeMillis())
        dao.upsert(started)
        check(!groupMutationBlocked(writeGeneration)) { "Group team dispatch crossed a restore" }
        started
    }

    internal suspend fun hasLegacyDiscussionReply(chatId: String, speakerId: String, since: Long): Boolean =
        groupChatMessageDao.hasLegacyDiscussionReply(chatId, speakerId, since)

    internal suspend fun deleteGenerationLedger(id: String, writeGeneration: Long) =
        editGenerationLedger(writeGeneration) { it.deleteById(id) }

    private suspend fun editGenerationLedger(
        writeGeneration: Long,
        edit: suspend (GroupChatGenerationLedgerDao) -> Unit,
    ): Boolean = db.withTransaction {
        if (groupMutationBlocked(writeGeneration)) return@withTransaction false
        edit(db.groupChatGenerationLedgerDao())
        check(!groupMutationBlocked(writeGeneration)) { "Group checkpoint crossed a restore" }
        true
    }

    suspend fun getGenerationLedger(id: String): GroupChatGenerationLedgerEntity? =
        withContext(Dispatchers.IO) { db.groupChatGenerationLedgerDao().getById(id) }

    suspend fun getPendingGenerationLedgers(): List<GroupChatGenerationLedgerEntity> =
        withContext(Dispatchers.IO) { db.groupChatGenerationLedgerDao().getPending() }

    // ── v2.x 群聊上下文管理:群共享文档 ──

    /** 把群共享文档列表序列化为 JSON 字符串。 */
    fun serializeSharedDocs(docs: List<GroupSharedDoc>): String {
        return AppJson.encodeToString(ListSerializer(GroupSharedDoc.serializer()), docs)
    }

    /** 把 sharedDocsJson 反序列化为列表。 */
    fun parseSharedDocs(chat: GroupChatEntity): List<GroupSharedDoc> =
        resultOf { decodeSharedDocs(chat) }.onError { _, _ ->
            Logger.w(logTag, "Could not decode group documents")
        }.getOrNull().orEmpty()

    private fun decodeSharedDocs(chat: GroupChatEntity): List<GroupSharedDoc> =
        if (chat.sharedDocsJson.isBlank()) emptyList()
        else AppJson.decodeFromString(ListSerializer(GroupSharedDoc.serializer()), chat.sharedDocsJson)

    /** v2.x: 解析观察者成员 id 列表(不参与默认轮转发言)。 */
    fun parseObserverIds(chat: GroupChatEntity): List<String> {
        if (chat.observerIdsJson.isBlank() || chat.observerIdsJson == "[]") return emptyList()
        return resultOf {
            AppJson.decodeFromString(ListSerializer(String.serializer()), chat.observerIdsJson)
        }.getOrNull() ?: emptyList()
    }

    /** v2.x: 序列化观察者成员 id 列表。 */
    fun serializeObserverIds(ids: List<String>): String {
        return AppJson.encodeToString(ListSerializer(String.serializer()), ids)
    }

    /**
     * v2.x: 添加一个群共享文档。
     *
     * @param chatId 群聊 id
     * @param title 文档标题
     * @param content 文档正文
     * @param docId 重试时沿用，避免重复保存
     */
    suspend fun addSharedDoc(
        chatId: String,
        title: String,
        content: String,
        docId: String,
        expectedGeneration: Long,
    ): Boolean = updateGroupContext(chatId, expectedGeneration) { chat ->
        if (title.isBlank() || content.isBlank()) return@updateGroupContext null
        val docs = decodeSharedDocs(chat)
        val cleanTitle = title.trim().takeCodePoints(200)
        val existing = docs.firstOrNull { it.id == docId }
        if (existing != null) {
            return@updateGroupContext chat.takeIf { existing.title == cleanTitle && existing.content == content }
        }
        chat.copy(sharedDocsJson = serializeSharedDocs(docs + GroupSharedDoc(docId, cleanTitle, content)))
    }

    /**
     * v2.x: 删除一个群共享文档。
     *
     * @param chatId 群聊 id
     * @param docId 文档 id
     */
    suspend fun removeSharedDoc(chatId: String, docId: String, expectedGeneration: Long): Boolean =
        updateGroupContext(chatId, expectedGeneration) { chat ->
            val docs = decodeSharedDocs(chat)
            if (docs.none { it.id == docId }) chat
            else chat.copy(sharedDocsJson = serializeSharedDocs(docs.filterNot { it.id == docId }))
    }

    // ── v2.x 群聊上下文管理:AI 专属上下文 ──

    /** 把成员专属上下文 Map 序列化为 JSON 字符串。 */
    fun serializeMemberPrivateContext(map: Map<String, String>): String {
        return AppJson.encodeToString(MapSerializer(String.serializer(), String.serializer()), map)
    }

    /** 把 memberPrivateContextJson 反序列化为 Map。 */
    fun parseMemberPrivateContext(chat: GroupChatEntity): Map<String, String> =
        resultOf { decodeMemberPrivateContext(chat) }.onError { _, _ ->
            Logger.w(logTag, "Could not decode group member context")
        }.getOrNull().orEmpty()

    private fun decodeMemberPrivateContext(chat: GroupChatEntity): Map<String, String> =
        if (chat.memberPrivateContextJson.isBlank()) emptyMap()
        else AppJson.decodeFromString(MapSerializer(String.serializer(), String.serializer()), chat.memberPrivateContextJson)

    /**
     * v2.x: 设置某个群成员的专属上下文。
     *
     * @param chatId 群聊 id
     * @param assistantId 成员 AI id
     * @param contextText 专属上下文文本(传空字符串则清除该成员的专属上下文)
     */
    suspend fun setMemberPrivateContext(
        chatId: String,
        assistantId: String,
        contextText: String,
        expectedGeneration: Long,
    ): Boolean = updateGroupContext(chatId, expectedGeneration) { chat ->
        if (assistantId !in parseMemberIds(chat)) return@updateGroupContext null
        val saved = decodeMemberPrivateContext(chat)
        val updated = if (contextText.isBlank()) saved - assistantId else saved + (assistantId to contextText)
        if (saved == updated) chat else chat.copy(memberPrivateContextJson = serializeMemberPrivateContext(updated))
    }

    private suspend fun updateGroupContext(
        chatId: String,
        expectedGeneration: Long,
        update: (GroupChatEntity) -> GroupChatEntity?,
    ): Boolean = withContext(Dispatchers.IO) {
        db.withTransaction {
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != expectedGeneration) return@withTransaction false
            val chat = groupChatDao.getById(chatId) ?: return@withTransaction false
            val updated = update(chat) ?: return@withTransaction false
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != expectedGeneration) return@withTransaction false
            if (updated != chat) groupChatDao.upsert(updated.copy(updatedAt = System.currentTimeMillis()))
            true
        }
    }
}
