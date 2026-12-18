package io.zer0.muse.data.session

import androidx.sqlite.db.SupportSQLiteDatabase
import io.zer0.ai.core.AttachmentRef
import io.zer0.common.AppJson
import kotlinx.serialization.builtins.ListSerializer
import java.util.Locale
import java.util.UUID

/** 旧表没有只读标记，先收窄至可独立阅读的字段，再由后续迁移标记容器。 */
internal object LegacyMiniFavoriteMigration {
    private const val PRIVATE_SESSIONS = "SELECT id FROM sessions WHERE isMiniPhone = 1"
    private const val PRIVATE_MESSAGES = "SELECT id FROM messages WHERE sessionId IN ($PRIVATE_SESSIONS)"
    private const val SAVED = "favorite = 1 AND deletedAt IS NULL AND trim(id) <> ''"

    fun preserve(db: SupportSQLiteDatabase) {
        if (!db.query("$PRIVATE_SESSIONS LIMIT 1").use { it.moveToFirst() }) return
        val sources = db.query(
            "SELECT s.id, COUNT(*) FROM sessions s JOIN messages m ON s.id = m.sessionId " +
                "WHERE s.isMiniPhone = 1 AND s.deletedAt IS NULL AND s.isAgentSession = 0 AND trim(s.id) <> '' " +
                "AND COALESCE(s.folderId, '') <> ? AND m.favorite = 1 AND m.deletedAt IS NULL AND trim(m.id) <> '' GROUP BY s.id",
            arrayOf(CARD_FAVORITE_SESSION_MARKER),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getString(0) to cursor.getInt(1))
            }
        }
        detachPrivateReferences(db)
        for ((source, count) in sources) {
            val container = reserveContainer(db, source, count)
            val ids = db.query(
                "SELECT id FROM messages WHERE sessionId = ? AND $SAVED",
                arrayOf(source),
            ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
            check(ids.size == count)
            for (id in ids) preserveOriginal(db, source, container, id)
            db.query("SELECT COUNT(*) FROM messages WHERE sessionId = ?", arrayOf(container)).use { cursor ->
                check(cursor.moveToFirst() && cursor.getInt(0) == count)
            }
        }
    }

    private fun reserveContainer(db: SupportSQLiteDatabase, source: String, count: Int): String {
        var id = LEGACY_MINI_FAVORITE_PREFIX + source
        while (db.query("SELECT id FROM sessions WHERE id = ?", arrayOf(id)).use { it.moveToFirst() }) {
            id = "$LEGACY_MINI_FAVORITE_PREFIX${UUID.randomUUID()}:$source"
        }
        db.execSQL(
            "INSERT INTO sessions (id, title, createdAt, updatedAt, lastMessagePreview, folderId, archived, ignoreMemory, messageCount) " +
                "VALUES (?, '', 0, 0, '', ?, 1, 1, CAST(? AS INTEGER))",
            arrayOf(id, CARD_FAVORITE_SESSION_MARKER, count.toString()),
        )
        return id
    }

    private fun detachPrivateReferences(db: SupportSQLiteDatabase) {
        // 保留原消息主键时，分段表的外键级联不会触发，必须先移除包含工具和思考内容的分段。
        db.execSQL("DELETE FROM message_parts WHERE messageId IN ($PRIVATE_MESSAGES)")
        // 升级事务可能尚未开启外键；显式清理与私信会话同生命周期的派生行。
        db.execSQL(
            "DELETE FROM tool_rounds WHERE turnId IN (SELECT turnId FROM conversation_turns WHERE sessionId IN ($PRIVATE_SESSIONS))",
        )
        for (table in listOf(
            "conversation_turns", "conversation_events", "session_branch_heads", "message_outbox",
            "generation_checkpoints", "artifacts",
        )) {
            db.execSQL("DELETE FROM $table WHERE sessionId IN ($PRIVATE_SESSIONS)")
        }
        db.execSQL("UPDATE sessions SET parentSessionId = NULL WHERE parentSessionId IN ($PRIVATE_SESSIONS)")
        db.execSQL("UPDATE sessions SET lastReadMessageId = NULL WHERE lastReadMessageId IN ($PRIVATE_MESSAGES)")
        for (field in listOf("parentMessageId", "parentGroupId", "translationSourceId", "variantGroupId")) {
            db.execSQL(
                "UPDATE messages SET $field = NULL WHERE $field IN ($PRIVATE_MESSAGES) AND sessionId NOT IN ($PRIVATE_SESSIONS)",
            )
        }
    }

    private fun preserveOriginal(db: SupportSQLiteDatabase, source: String, container: String, id: String) {
        val metadata = db.query(
            "SELECT role, content, attachmentsJson FROM messages WHERE id = ? AND sessionId = ? AND $SAVED",
            arrayOf(id, source),
        ).use { cursor ->
            check(cursor.moveToFirst())
            val role = cursor.getString(0).uppercase(Locale.ROOT)
            require(role in setOf("USER", "ASSISTANT", "SYSTEM", "TOOL"))
            val contentLength = cursor.getString(1).length
            val attachments = safeAttachments(cursor.getString(2))
            arrayOf(container, role, contentLength.toString(), attachments, id, source)
        }
        // 原地更新以保留 ID、正文、时间、文件引用和分组；只允许旧表中独立展示需要的元数据通过。
        db.execSQL(
            "UPDATE messages SET sessionId = ?, role = ?, contentLength = CAST(? AS INTEGER), attachmentsJson = ?, " +
                "reasoning = NULL, thinkingSignature = NULL, thinkingEncryptedContent = NULL, modelId = NULL, " +
                "seq = 0, commitSeq = 0, parentMessageId = NULL, parentGroupId = NULL, citationUrlsJson = '[]', " +
                "ragCitationsJson = '[]', artifactIdsJson = '[]', moodSkin = NULL, mood = NULL, reflection = NULL, " +
                "reaction = NULL, variantGroupId = NULL, variantIndex = 0, variantCount = 1, toolCallInfoJson = NULL, " +
                "durationMs = NULL, promptTokens = NULL, completionTokens = NULL, reasoningTokens = NULL, " +
                "cachedTokens = NULL, cacheWriteTokens = NULL, translationSourceId = NULL, translationsJson = '{}' " +
                "WHERE id = ? AND sessionId = ? AND $SAVED",
            metadata,
        )
    }

    private fun safeAttachments(raw: String): String {
        // 不保留气泡范围和草稿信息；解析失败回滚升级，防止合法附件被静默丢弃。
        val entries = when {
            raw.isBlank() -> emptyList()
            raw.trimStart().startsWith("[") -> AppJson.decodeFromString(ListSerializer(AttachmentRef.serializer()), raw)
            else -> AppJson.decodeFromString(MessageAttachmentPayload.serializer(), raw).attachments
        }
        val safe = entries.filter { attachment ->
            val path = attachment.workspacePath
            attachment.name.isNotBlank() && (path == null || (
                !path.startsWith('/') && !path.contains('\\') && !path.contains(':') &&
                    path.split('/').all { it.isNotBlank() && it != "." && it != ".." }
                ))
        }
        return MessageAttachmentPayload(attachments = safe).encode()
    }
}
