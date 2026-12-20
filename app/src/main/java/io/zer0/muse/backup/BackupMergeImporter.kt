package io.zer0.muse.backup

import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.data.session.ConversationTurnEntity
import io.zer0.muse.data.session.LEGACY_MINI_FAVORITE_PREFIX
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MessagePartEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.isFavoriteSnapshotContainer
import io.zer0.muse.ui.chat.ChatInputDraft
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import java.util.UUID
import kotlin.uuid.Uuid

/**
 * 叠加导入（[BackupImportMode.MERGE]）的被并侧。
 *
 * 与覆盖导入的分工：
 * - 覆盖导入走 [BackupService] 既有的「清空 → 写入 → 对账」链路，一行不改；
 * - 叠加导入只认对话记录（session / message / conversationTurn / messagePart），
 *   其余类型（助手、技能、知识库、自动化、设置、记忆）一律忽略。
 *
 * 为什么必须换 id：备份里的 sessions.id / messages.id 是本机的全局唯一主键。
 * 直接按原 id `insert` 会撞主键失败，按原 id `upsert` 会**覆盖用户现有会话**——
 * 那就不是叠加了。所以每条会话与消息都生成新 id，并把引用关系整体重映射。
 *
 * 为什么用「确定性映射 + 每次导入一个盐」：
 * 消息行可能先于它所属的会话行到达，若用递增序号映射就必须知道全部会话才能算。
 * 这里用 `新 id = 前缀 + 原始 id + 盐` 的哈希，任意顺序都能算出同一个结果；
 * 盐每次导入不同，因此重复导入同一份备份得到的是多份副本，互不覆盖。
 */
internal class BackupMergeImporter(
    private val db: MuseDb,
) {
    private val json = AppJson
    private val importedSessions = mutableMapOf<String, String>()
    private val sourceSessions = mutableSetOf<String>()
    private val isolated = LegacyMiniFavoriteRestore()

    /** 本次导入的唯一盐：决定"同名再导一次"是新增副本而不是覆盖。 */
    private val salt: String = UUID.randomUUID().toString().take(8)

    var skippedMiniPhoneSessions: Int = 0
        private set
    var skippedMiniPhoneMessages: Int = 0
        private set
    var transactionSession: String? = null
        private set

    var skippedRecords: Int = 0
        private set

    suspend fun importedSessionId(original: String): String? =
        importedSessions[original]?.takeIf { db.sessionDao().getById(it) != null }

    suspend fun importedConversationId(original: String): String? =
        importedSessionId(original)?.takeUnless { it.startsWith(LEGACY_MINI_FAVORITE_PREFIX) }

    fun isPrivateConversation(id: String): Boolean = isolated.isPrivateConversation(id)

    suspend fun commit(
        readRecords: suspend (String, suspend (JsonObject) -> Unit) -> Unit,
        attachments: BackupMergeAttachments,
    ): Pair<Int, Int> {
        readRecords("session") {
            val session = json.decodeFromJsonElement(SessionEntity.serializer(), it.getValue("data"))
            isolated.register(session)
            sourceSessions += session.id
        }
        if (isolated.hasIsolatedSources) {
            readRecords("message") { isolated.registerMessage(json.decodeFromJsonElement(MessageEntity.serializer(), it.getValue("data"))) }
        }
        var sessions = 0
        var messages = 0
        suspend fun insertSession(sourceId: String, target: SessionEntity) {
            check(db.sessionDao().getById(target.id) == null) { "叠加导入会话主键冲突" }
            db.sessionDao().insert(target)
            importedSessions[sourceId] = target.id
            if (transactionSession == null) transactionSession = target.id
            sessions++
        }
        suspend fun insertIsolatedSession(sourceId: String) {
            val target = isolated.container(sourceId, keepExistingName = false) { db.sessionDao().getById(it) != null }
            if (target != null) insertSession(sourceId, target)
        }
        readRecords("session") { record ->
            val source = json.decodeFromJsonElement(SessionEntity.serializer(), record.getValue("data"))
            when {
                source.isMiniPhone -> {
                    skippedMiniPhoneSessions++
                    skippedRecords++
                }
                isolated.isIsolatedSession(source.id) -> insertIsolatedSession(source.id)
                else -> insertSession(source.id, rekey(source.copy(inputDraft = attachments.draft(source.inputDraft))))
            }
        }
        readRecords("message") { record ->
            val source = json.decodeFromJsonElement(MessageEntity.serializer(), record.getValue("data"))
            isolated.validateContextOnly(source)
            val isolatedFavorite = isolated.isIsolatedSession(source.sessionId)
            val imported = if (isolatedFavorite) {
                if (!isolated.shouldKeep(source)) {
                    skippedRecords++
                    skippedMiniPhoneMessages++
                    return@readRecords
                }
                insertIsolatedSession(source.sessionId)
                isolated.snapshot(source, newMessageId(source.id))
            } else {
                if (importedSessionId(source.sessionId) == null) {
                    skippedRecords++
                    return@readRecords
                }
                remapMessage(isolated.cleanOrdinaryMessage(source))
            }
            check(imported.id.isNotBlank() && db.messageDao().getByMessageId(imported.id) == null) {
                "叠加导入消息主键冲突"
            }
            db.messageDao().upsert(attachments.message(imported, isolatedFavorite))
            messages++
        }
        readRecords("conversationTurn") { record ->
            val source = json.decodeFromJsonElement(ConversationTurnEntity.serializer(), record.getValue("data"))
            if (isolated.isIsolatedSession(source.sessionId) || importedSessionId(source.sessionId) == null ||
                isolated.isIsolatedMessage(source.inputUserMessageId) || isolated.isIsolatedMessage(source.assistantMessageId)
            ) {
                skippedRecords++
            } else {
                db.conversationTurnDao().upsert(remapTurn(source))
            }
        }
        val parts = ArrayList<MessagePartEntity>(64)
        readRecords("messagePart") { record ->
            val source = json.decodeFromJsonElement(MessagePartEntity.serializer(), record.getValue("data"))
            val messageId = newMessageId(source.messageId)
            if (isolated.isIsolatedMessage(source.messageId) || db.messageDao().getByIds(listOf(messageId)).isEmpty()) {
                skippedRecords++
            } else {
                parts.add(attachments.part(source.copy(messageId = messageId)))
                if (parts.size >= 64) {
                    db.messagePartDao().upsertAll(parts)
                    parts.clear()
                }
            }
        }
        if (parts.isNotEmpty()) db.messagePartDao().upsertAll(parts)
        if (skippedRecords > 0) Logger.w(TAG, "叠加导入跳过 $skippedRecords 条旧小手机记录或孤儿记录")
        return sessions to messages
    }

    private fun rekey(source: SessionEntity): SessionEntity {
        val newId = newSessionId(source.id)
        val draft = ChatInputDraft.decode(source.inputDraft)
        val reply = draft.reply
        val inputDraft = if (reply == null && draft.branchId.isNullOrEmpty()) {
            source.inputDraft
        } else {
            draft.copy(
                reply = reply?.let { it.copy(sourceId = Uuid.parse(newMessageId(it.sourceId.toString()))) },
                branchId = draft.branchId?.let(::newMessageId),
            ).encode()
        }
        val keepsCardSnapshot = source.isFavoriteSnapshotContainer()
        return source.copy(
            id = newId,
            parentSessionId = source.parentSessionId?.takeIf { it in sourceSessions && !isolated.isPrivateConversation(it) }?.let(::newSessionId),
            inputDraft = inputDraft,
            pinned = false,
            // 收藏快照的哨兵用于来源判定和删除保护，普通文件夹属于原设备。
            folderId = source.folderId.takeIf { keepsCardSnapshot },
            // 未读状态属于原设备的阅读进度，合并后统一视为已读。
            lastReadMessageId = null,
            lastReadCount = 0,
            // 合并的会话要在首轮重建上下文，否则历史进不去模型视野。
            warmupPending = !keepsCardSnapshot,
            // 原会话若还是"未完成生成"状态，合并进来会立刻被后台当成活任务，这里落定。
            updatedAt = maxOf(source.updatedAt, source.createdAt),
        )
    }

    private fun remapMessage(source: MessageEntity): MessageEntity {
        val newSessionId = newMessageSessionRef(source.sessionId)
        return source.copy(
            id = newMessageId(source.id),
            sessionId = newSessionId,
            parentMessageId = source.parentMessageId?.let { newMessageId(it) },
            variantGroupId = source.variantGroupId?.let(::newMessageId),
            parentGroupId = source.parentGroupId?.let { newMessageId(it) },
            translationSourceId = source.translationSourceId?.let { newMessageId(it) },
            replyToMessageId = source.replyToMessageId?.let(::newMessageId),
            attachmentsJson = remapBubbleReplies(source.attachmentsJson),
        )
    }

    private fun remapBubbleReplies(raw: String): String {
        if ("replyToMessageId" !in raw) return raw
        val obj = runCatching { AppJson.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return raw
        val bubbles = obj["userBubbles"] as? JsonArray ?: return raw
        val mapped = bubbles.map { element ->
            val bubble = element as? JsonObject ?: return@map element
            val id = bubble["replyToMessageId"] as? JsonPrimitive ?: return@map element
            if (!id.isString) return@map element
            JsonObject(bubble + ("replyToMessageId" to JsonPrimitive(newMessageId(id.content))))
        }
        return if (mapped == bubbles) raw else JsonObject(obj + ("userBubbles" to JsonArray(mapped))).toString()
    }

    private fun remapTurn(source: ConversationTurnEntity): ConversationTurnEntity = source.copy(
        turnId = newTurnId(source.turnId),
        sessionId = newMessageSessionRef(source.sessionId),
        inputUserMessageId = newMessageId(source.inputUserMessageId),
        assistantMessageId = newMessageId(source.assistantMessageId),
    )

    private fun newSessionId(original: String): String =
        if (original.isBlank()) "merged-$salt-${UUID.randomUUID()}" else "merged-$salt-${stableToken(original)}"

    private fun newMessageId(original: String): String =
        if (original.isBlank()) "" else UUID.nameUUIDFromBytes("muse-merge/$salt/$original".encodeToByteArray()).toString()

    private fun newTurnId(original: String): String = if (original.isBlank()) "" else "mergedt-$salt-${stableToken(original)}"

    private fun newMessageSessionRef(original: String): String = if (original.isBlank()) "" else newSessionId(original)

    private fun stableToken(original: String): String = UUID.nameUUIDFromBytes("muse-merge/$salt/$original".encodeToByteArray()).toString()

    private companion object {
        const val TAG = "BackupMergeImporter"
    }
}
