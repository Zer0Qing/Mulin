package io.zer0.muse.backup

import io.zer0.ai.core.AttachmentRef
import io.zer0.common.AppJson
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.data.session.CARD_FAVORITE_SESSION_MARKER
import io.zer0.muse.data.session.LEGACY_MINI_FAVORITE_PREFIX
import io.zer0.muse.data.session.MessageAttachmentPayload
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.isLegacyMiniFavoriteContainer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.UUID

internal fun MessageEntity.requireContextOnlyState() {
    require(contextOnly && superseded && !favorite && role == "USER") {
        "备份包含无效的只读收藏上下文"
    }
}

internal class LegacyMiniFavoriteRestore(private val images: BackupImageTransfer? = null) {
    private val incomingIds = mutableSetOf<String>()
    private val oldTurns = mutableMapOf<String, String>()
    private var repairLegacyLinks = false
    var skippedLegacyLinks = 0
        private set

    fun inspectLegacyTurn(turn: String, session: String) {
        require(oldTurns.put(turn, session) == null) { "Duplicate turn in backup" }
    }

    fun enableLegacyLinkRepair() {
        repairLegacyLinks = true
    }

    // Older snapshots could omit an expired session while retaining its internal navigation rows.
    // Never skip a user message, attachment, favourite, or any record in a current-format backup.
    fun skipLegacyLink(type: String, data: kotlinx.serialization.json.JsonElement?): Boolean {
        if (!repairLegacyLinks || data !is kotlinx.serialization.json.JsonObject) return false
        fun field(name: String) = (data[name] as? kotlinx.serialization.json.JsonPrimitive)
            ?.takeIf { it.isString }?.content?.takeIf(String::isNotBlank)
        val session = when (type) {
            "conversationTurn", "conversationEvent", "sessionBranchHead" -> field("sessionId")
            "toolRound" -> field("turnId")?.let { oldTurns[it] }
            else -> null
        } ?: return false
        if (session in incomingIds) return false
        skippedLegacyLinks++
        return true
    }

    private val legacy = mutableMapOf<String, SessionEntity>()
    private val contextOnlySources = mutableSetOf<String>()
    private val preserved = mutableMapOf<String, SessionEntity>()
    private val allocated = mutableMapOf<String, String>()
    private val seenMessages = mutableSetOf<String>()
    private val isolatedMessages = mutableSetOf<String>()
    private val isolatedTurns = mutableSetOf<String>()
    private val keptFiles = mutableSetOf<String>()
    private val omittedFiles = mutableSetOf<String>()
    private val retainedCounts = mutableMapOf<String, Int>()
    val hasIsolatedSources: Boolean get() = legacy.isNotEmpty() || preserved.isNotEmpty()

    fun register(session: SessionEntity) {
        require(incomingIds.add(session.id)) { "备份会话主键重复，无法安全恢复收藏" }
        // 普通归档会话也可能占用此前缀；只有同时声明收藏标记的会话才申请只读容器身份。
        if (session.folderId == CARD_FAVORITE_SESSION_MARKER && session.id.startsWith(LEGACY_MINI_FAVORITE_PREFIX)) {
            require(session.isLegacyMiniFavoriteContainer() && session.assistantId == "default") {
                "备份包含无效的旧小手机收藏容器"
            }
            preserved[session.id] = session
        } else if (session.isMiniPhone) {
            legacy[session.id] = session
        } else if (session.isAgentSession && !session.externalA2aSession && session.folderId != CARD_FAVORITE_SESSION_MARKER) {
            contextOnlySources += session.id
        }
        images?.register("inputDraft", session.inputDraft, if (isIsolatedSession(session.id)) omittedFiles else keptFiles)
    }

    fun registerOutbox(row: io.zer0.muse.data.session.MessageOutboxEntity, retained: Boolean) {
        if (!hasIsolatedSources) return
        val files = if (retained) keptFiles else omittedFiles
        images?.register("imageBase64Json", row.imageBase64Json, files)
        images?.register("payloadJson", row.payloadJson, files)
    }

    fun validateContextOnly(message: MessageEntity) {
        if (message.contextOnly) {
            message.requireContextOnlyState()
            requireContextOnlySource(message.sessionId)
        }
    }

    fun requireContextOnlySource(sessionId: String) {
        require(sessionId in contextOnlySources) { "备份包含不属于智能体会话的只读收藏上下文" }
    }

    fun isIsolatedSession(id: String): Boolean = id in legacy || id in preserved
    fun isPrivateConversation(id: String): Boolean =
        isIsolatedSession(id) || (id !in incomingIds && id.startsWith(LEGACY_MINI_FAVORITE_PREFIX))

    fun isIsolatedMessage(id: String): Boolean = id in isolatedMessages
    fun importedId(id: String): String? = allocated[id]

    fun shouldKeep(message: MessageEntity): Boolean {
        if (message.sessionId in preserved) {
            require(message.id.isNotBlank() && message.deletedAt == null && message.superseded) {
                "备份包含无效的只读收藏消息"
            }
            return true
        }
        val source = checkNotNull(legacy[message.sessionId])
        return source.id.isNotBlank() && source.deletedAt == null &&
            !source.isAgentSession && !source.externalA2aSession && source.folderId != CARD_FAVORITE_SESSION_MARKER &&
            message.favorite && message.deletedAt == null && message.id.isNotBlank()
    }

    fun registerMessage(message: MessageEntity, packageName: String? = null) {
        require(seenMessages.add(message.id)) { "备份消息主键重复，无法安全恢复收藏" }
        val isolated = isIsolatedSession(message.sessionId)
        val accepted = !isolated || shouldKeep(message)
        if (isolated) {
            isolatedMessages += message.id
            if (accepted) retainedCounts[message.sessionId] = retainedCounts.getOrDefault(message.sessionId, 0) + 1
        }
        if (packageName != null) {
            addFileReferences(message, packageName, if (accepted) keptFiles else omittedFiles)
        }
    }

    fun registerGroupMessage(message: GroupChatMessageEntity, packageName: String) {
        images?.register("imageBase64Json", message.imageBase64Json, keptFiles)
        if (omittedFiles.isEmpty()) return
        // 仅在旧私信也引用该文件时需要豁免。路径重定位后会丢失备份内的原始键。
        fun keep(value: String) {
            val path = BackupBinaryFiles.privateFileReferencePath(value, packageName) ?: return
            if (path in omittedFiles) keptFiles += path
        }
        AppJson.decodeFromString(ListSerializer(String.serializer()), message.imageBase64Json).forEach(::keep)
        message.videoFileUri?.let(::keep)
    }

    fun registerTurn(turnId: String, sessionId: String) {
        if (isIsolatedSession(sessionId)) isolatedTurns += turnId
    }

    fun shouldRestoreFile(path: String): Boolean = path !in omittedFiles || path in keptFiles

    /** An imported container is reserved before the first message so every record uses the same ID. */
    suspend fun container(
        originalId: String,
        keepExistingName: Boolean,
        exists: suspend (String) -> Boolean,
    ): SessionEntity? {
        if (originalId in allocated) return null
        val original = preserved[originalId] ?: checkNotNull(legacy[originalId])
        val suffix = originalId.removePrefix(LEGACY_MINI_FAVORITE_PREFIX)
        var id = LEGACY_MINI_FAVORITE_PREFIX + suffix
        if (!(keepExistingName && originalId in preserved)) {
            while ((id in incomingIds && id != originalId) || id in allocated.values || exists(id)) {
                id = LEGACY_MINI_FAVORITE_PREFIX + UUID.randomUUID() + ":" + suffix
            }
        }
        check(!exists(id)) { "旧小手机收藏容器与已有会话冲突" }
        allocated[originalId] = id
        return SessionEntity(
            id = id,
            title = "",
            createdAt = if (originalId in preserved) original.createdAt else 0L,
            updatedAt = if (originalId in preserved) original.updatedAt else 0L,
            archived = true,
            folderId = CARD_FAVORITE_SESSION_MARKER,
            ignoreMemory = true,
            messageCount = retainedCounts.getOrDefault(originalId, 0),
        )
    }

    fun snapshot(message: MessageEntity, id: String = message.id): MessageEntity {
        require(!message.contextOnly) { "只读收藏上下文不能转换为旧小手机快照" }
        val role = message.role.uppercase(java.util.Locale.ROOT)
        require(role in setOf("USER", "ASSISTANT", "SYSTEM", "TOOL")) { "旧小手机收藏的消息角色不受支持" }
        val attachments = readAttachments(message.attachmentsJson).filter(::safeAttachment)
        return MessageEntity(
            id = id,
            sessionId = checkNotNull(allocated[message.sessionId]),
            role = role,
            content = message.content,
            createdAt = message.createdAt,
            favorite = message.favorite,
            favoriteTag = message.favoriteTag,
            superseded = true,
            imageUrlsJson = message.imageUrlsJson,
            imageBase64Json = message.imageBase64Json,
            voiceUri = message.voiceUri,
            voiceDurationMs = message.voiceDurationMs,
            videoFileUri = message.videoFileUri,
            attachmentsJson = MessageAttachmentPayload(attachments).encode(),
            contentLength = message.content.length,
        )
    }

    fun cleanOrdinaryMessage(message: MessageEntity): MessageEntity = if (!hasIsolatedSources) message else message.copy(
        parentMessageId = message.parentMessageId?.takeUnless(::isIsolatedMessage),
        parentGroupId = message.parentGroupId?.takeUnless(::isIsolatedMessage),
        replyToMessageId = message.replyToMessageId?.takeUnless(::isIsolatedMessage),
        translationSourceId = message.translationSourceId?.takeUnless(::isIsolatedMessage),
        variantGroupId = message.variantGroupId?.takeUnless(::isIsolatedMessage),
    )

    fun hasPrivateContext(data: JsonElement?): Boolean = when (data) {
        is JsonObject -> data.any { (key, value) ->
            val id = (value as? JsonPrimitive)?.contentOrNull
            when {
                id == null -> hasPrivateContext(value)
                key in sessionReferences -> isPrivateConversation(id)
                key in messageReferences -> isIsolatedMessage(id)
                key == "turnId" -> id in isolatedTurns
                else -> false
            }
        }
        is JsonArray -> data.any(::hasPrivateContext)
        else -> false
    }

    private fun readAttachments(raw: String): List<AttachmentRef> = when {
        raw.isBlank() -> emptyList()
        raw.trimStart().startsWith("[") -> AppJson.decodeFromString(ListSerializer(AttachmentRef.serializer()), raw)
        else -> AppJson.decodeFromString(MessageAttachmentPayload.serializer(), raw).attachments
    }

    private fun safeAttachment(attachment: AttachmentRef): Boolean {
        val path = attachment.workspacePath ?: return attachment.name.isNotBlank()
        return attachment.name.isNotBlank() && !path.startsWith('/') && !path.contains('\\') &&
            !path.contains(':') && path.split('/').all { it.isNotBlank() && it != "." && it != ".." }
    }

    private fun addFileReferences(message: MessageEntity, pkg: String, target: MutableSet<String>) {
        fun path(value: String) {
            BackupBinaryFiles.privateFileReferencePath(value, pkg)?.let(target::add)
        }
        listOf(message.imageUrlsJson, message.imageBase64Json).forEach { encoded ->
            images?.register("imageBase64Json", encoded, target)
            AppJson.decodeFromString(ListSerializer(String.serializer()), encoded).forEach(::path)
        }
        message.voiceUri?.let(::path)
        message.videoFileUri?.let(::path)
        readAttachments(message.attachmentsJson).filter(::safeAttachment).forEach { attachment ->
            attachment.workspacePath?.let { path("workspace/$it") }
        }
    }

    private companion object {
        val sessionReferences = setOf(
            "sessionId", "session_id", "originSessionId", "sourceSessionId", "parentSessionId",
            "childSessionId", "chatSessionId", "conversationId", "canonicalAgentSessionId",
        )
        val messageReferences = setOf(
            "messageId", "message_id", "sourceMessageId", "parentMessageId", "anchorMessageId",
            "userMessageId", "inputUserMessageId", "assistantMessageId", "replyToMessageId", "requestMessageId",
            "lastReadMessageId", "resultMessageId", "previousMessageId",
        )
    }
}
