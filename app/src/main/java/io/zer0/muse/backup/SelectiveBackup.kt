package io.zer0.muse.backup

import androidx.room.withTransaction
import io.zer0.common.AppJson
import io.zer0.muse.data.quicknote.QuickNoteEntity
import io.zer0.muse.data.session.CARD_FAVORITE_SESSION_MARKER
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MessageFtsManager
import io.zer0.muse.data.session.MessageFtsRuntime
import io.zer0.muse.transformer.InternalMarkupSanitizer
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import java.io.File
import io.zer0.common.Hashing
import java.util.UUID

// Older readers must reject a partial archive before reaching their full replacement path.
internal const val SELECTIVE_BACKUP_VERSION = 9
internal const val SCOPED_CONTENT_BACKUP_VERSION = 10

internal fun isSelectiveBackupVersion(version: Int): Boolean =
    version == SELECTIVE_BACKUP_VERSION || version == SCOPED_CONTENT_BACKUP_VERSION

internal class BackupRestoreChanged : IllegalStateException("Backup restore differences changed")

internal enum class SelectiveBackupCategory(val recordTypes: Set<String>) {
    CHATS(setOf("session", "message")),
    NOTES(setOf("quickNote")),
    LIBRARIES(setOf("knowledgeBase", "knowledgeDoc")),
    ASSISTANTS(setOf("assistant")),
    MEMORY(setOf("fact")),
    PREFERENCES(setOf("settings"));

    val standalone: Boolean get() = this == MEMORY || this == PREFERENCES
}

internal data class BackupCategoryDifference(
    val incoming: Int,
    val conflicts: Int,
    val messages: Int,
    val copyable: Int,
    val copyMessages: Int,
    internal val fingerprint: String,
    val replaceable: Int = 0,
) {
    val additions: Int get() = incoming - conflicts
}

internal data class SelectiveRestore(
    val categories: Map<SelectiveBackupCategory, BackupCategoryDifference>,
    val keepBoth: Boolean = false,
    val useBackup: Boolean = false,
) {
    init {
        require(!keepBoth || !useBackup)
        require(categories.keys.none { it.standalone } || categories.size == 1)
        require(categories.values.any { it.canApply(keepBoth, useBackup) })
    }
}

internal fun BackupCategoryDifference.canApply(keepBoth: Boolean, useBackup: Boolean): Boolean =
    additions > 0 || keepBoth && copyable > 0 || useBackup && replaceable > 0

internal data class BackupRestoreChoice(
    val mode: BackupImportMode,
    val selective: SelectiveRestore? = null,
)

internal data class BackupExportEstimate(
    val bytes: Long,
    val sessions: Int,
    val messages: Int,
    val notes: Int,
    val scopedEntries: Int = 0,
)

internal fun SessionEntity.isSelectableHistory(): Boolean =
    id.isNotBlank() && assistantId == "default" && deletedAt == null && !isMiniPhone && !isLocked &&
        !isAgentSession && !externalA2aSession && folderId != CARD_FAVORITE_SESSION_MARKER

internal fun MessageEntity.isSelectableHistory(): Boolean =
    id.isNotBlank() && deletedAt == null && !contextOnly &&
        role in setOf("USER", "ASSISTANT", "user", "assistant") && !content.hasDeviceReference() &&
        (content.isNotBlank() || !imageBase64Json.isBlank() && imageBase64Json != "[]" ||
            !imageUrlsJson.isBlank() && imageUrlsJson != "[]")

internal fun QuickNoteEntity.isSelectableNote(): Boolean =
    id.isNotBlank() && !deleted && !encrypted && encryptedContent.isBlank() && !content.hasDeviceReference() &&
        attachmentsJson.let { it.isBlank() || it.trim() == "[]" }

internal fun SessionEntity.portableHistory() = SessionEntity(
    id = id,
    title = title,
    createdAt = createdAt,
    updatedAt = updatedAt,
    archived = archived,
    ignoreMemory = true,
    warmupPending = true,
)

internal fun MessageEntity.portableHistory(images: String = "[]") = MessageEntity(
    id = id,
    sessionId = sessionId,
    role = role.uppercase(java.util.Locale.ROOT),
    content = content,
    createdAt = createdAt,
    seq = seq,
    commitSeq = commitSeq,
    contentLength = content.length,
    imageBase64Json = images,
    favorite = favorite,
    favoriteTag = favoriteTag,
    superseded = superseded,
    contextOnly = contextOnly,
    parentMessageId = parentMessageId,
    parentGroupId = parentGroupId,
    replyToMessageId = replyToMessageId,
    variantGroupId = variantGroupId,
    variantIndex = variantIndex,
    variantCount = variantCount,
)

internal fun QuickNoteEntity.portableText() = QuickNoteEntity(
    id = id,
    title = title,
    content = content,
    tags = tags,
    createdAt = createdAt,
    updatedAt = updatedAt,
    folder = folder,
    contentType = contentType,
)

internal fun selectiveRestoreId(type: String, original: String): String =
    UUID.nameUUIDFromBytes("mulin-scoped/$type/$original".encodeToByteArray()).toString()

internal class SelectiveBackupRestore(private val db: MuseDb) {
    suspend fun preview(file: File): Map<SelectiveBackupCategory, BackupCategoryDifference> =
        db.withTransaction { inspect(file).differences }

    suspend fun restore(
        file: File,
        selection: SelectiveRestore,
        copyTitle: (String) -> String,
    ): BackupImportSummary = db.withTransaction {
        val current = inspect(file)
        if (selection.categories.any { (type, difference) -> current.differences[type] != difference }) {
            throw BackupRestoreChanged()
        }
        val addedChats = current.chats.filterValues { it.match.canAdd(selection.keepBoth) }
        var messages = 0
        if (SelectiveBackupCategory.CHATS in selection.categories) {
            for ((id, chat) in addedChats) {
                db.sessionDao().insert(
                    chat.source.portableHistory().copy(
                        id = selectiveRestoreId("session", id),
                        title = if (chat.match == LocalMatch.CONFLICT) copyTitle(chat.source.title) else chat.source.title,
                        messageCount = chat.messages,
                        lastMessagePreview = chat.lastPreview,
                        lastReadCount = chat.messages,
                    ),
                )
            }
            readScopedRecords(file) { type, record ->
                if (type == "message") {
                    val source = AppJson.decodeFromJsonElement(MessageEntity.serializer(), record.getValue("data"))
                    val images = if (source.sessionId in addedChats && source.isSelectableHistory()) source.scopedImages() else "[]"
                    if (source.sessionId in addedChats && source.isSelectableHistory() &&
                        (source.content.isNotBlank() || images != "[]")
                    ) {
                        val mappedId = selectiveRestoreId("message", source.id)
                        check(db.messageDao().getByMessageId(mappedId) == null) { "Restored message ID already exists" }
                        val chat = addedChats.getValue(source.sessionId)
                        fun groupLink(id: String?) =
                            id?.takeIf { it in chat.groupIds || it in chat.messageIds }
                                ?.let { selectiveRestoreId("message", it) }
                        fun link(id: String?, choices: Set<String>) =
                            id?.takeIf { it in choices }?.let { selectiveRestoreId("message", it) }
                        db.messageDao().upsert(
                            source.portableHistory(images).copy(
                                id = mappedId,
                                sessionId = selectiveRestoreId("session", source.sessionId),
                                parentMessageId = link(source.parentMessageId, chat.messageIds),
                                parentGroupId = groupLink(source.parentGroupId),
                                replyToMessageId = link(source.replyToMessageId, chat.messageIds),
                                variantGroupId = link(source.variantGroupId, chat.groupIds),
                            ),
                        )
                        if (!MessageFtsRuntime.useFts5) {
                            db.messageFtsDao().insertFts(
                                mappedId,
                                MessageFtsManager.toNgram(InternalMarkupSanitizer.searchableContent(source.content)),
                            )
                        }
                        messages++
                    }
                }
            }
        }
        var notes = 0
        val replacedNotes = mutableSetOf<String>()
        if (SelectiveBackupCategory.NOTES in selection.categories) {
            readScopedRecords(file) { type, record ->
                if (type == "quickNote") {
                    val source = AppJson.decodeFromJsonElement(QuickNoteEntity.serializer(), record.getValue("data"))
                    val candidate = current.notes[source.id]
                    if (candidate != null && source.isSelectableNote()) {
                        val local = candidate.target
                        if (selection.useBackup && local != null && candidate.match == LocalMatch.CONFLICT) {
                            check(replacedNotes.add(local.id)) { "Duplicate scoped note target" }
                            db.quickNoteDao().upsert(local.copy(
                                title = source.title, content = source.content, tags = source.tags,
                                folder = source.folder, contentType = source.contentType, updatedAt = source.updatedAt,
                            ))
                            notes++
                        } else if (candidate.match.canAdd(selection.keepBoth)) {
                            val target = source.portableText().copy(
                                id = selectiveRestoreId("note", source.id),
                                title = if (candidate.match == LocalMatch.CONFLICT) copyTitle(source.title) else source.title,
                            )
                            check(db.quickNoteDao().insertMissing(listOf(target)).single() != -1L) { "Restored note ID already exists" }
                            notes++
                        }
                    }
                }
            }
        }
        BackupImportSummary(
            mode = BackupImportMode.MERGE,
            sessions = addedChats.size.takeIf { SelectiveBackupCategory.CHATS in selection.categories } ?: 0,
            messages = messages,
            quickNotes = notes,
        )
    }

    private enum class LocalMatch {
        NEW, CONFLICT, RESTORED;

        fun canAdd(keepBoth: Boolean): Boolean = this == NEW || keepBoth && this == CONFLICT
    }

    private data class Chat(
        val source: SessionEntity,
        val match: LocalMatch,
        var messages: Int = 0,
        var lastMessageAt: Long = Long.MIN_VALUE,
        var lastPreview: String = "",
        val messageIds: MutableSet<String> = mutableSetOf(),
        val groupIds: MutableSet<String> = mutableSetOf(),
    )

    private data class Inspection(
        val chats: Map<String, Chat>,
        val notes: Map<String, NoteMatch>,
        val differences: Map<SelectiveBackupCategory, BackupCategoryDifference>,
    )

    private data class NoteMatch(val match: LocalMatch, val target: QuickNoteEntity?)

    private suspend fun inspect(file: File): Inspection {
        val chats = linkedMapOf<String, Chat>()
        val notes = linkedMapOf<String, NoteMatch>()
        val sourceFingerprint = file.validatedBackupInput().use { Hashing.sha256Hex(it) }
        val chatTitles = localTitles("SELECT title FROM sessions WHERE deletedAt IS NULL AND assistantId = 'default' AND isAgentSession = 0 AND external_a2a_session = 0")
        val noteTitles = localNoteTargets()
        readScopedRecords(file) { type, record ->
            when (type) {
                "session" -> {
                    val source = AppJson.decodeFromJsonElement(SessionEntity.serializer(), record.getValue("data"))
                    if (source.isSelectableHistory()) {
                        val match = when {
                            db.sessionDao().getById(selectiveRestoreId("session", source.id)) != null -> LocalMatch.RESTORED
                            db.sessionDao().getById(source.id) != null || normalizedTitle(source.title) in chatTitles -> LocalMatch.CONFLICT
                            else -> LocalMatch.NEW
                        }
                        check(chats.put(source.id, Chat(source, match)) == null) { "Duplicate scoped session" }
                    }
                }
                "quickNote" -> {
                    val source = AppJson.decodeFromJsonElement(QuickNoteEntity.serializer(), record.getValue("data"))
                    if (source.isSelectableNote()) {
                        val copy = db.quickNoteDao().getById(selectiveRestoreId("note", source.id))
                        val exact = db.quickNoteDao().getById(source.id)
                        val named = noteTitles[normalizedTitle(source.title)]
                        val target = (exact ?: named?.singleOrNull()?.let { db.quickNoteDao().getById(it) })
                            ?.takeIf { it.isSelectableNote() && it.reminderAt == 0L }
                        val match = when {
                            copy != null -> LocalMatch.RESTORED
                            exact != null || named != null -> LocalMatch.CONFLICT
                            else -> LocalMatch.NEW
                        }
                        check(notes.put(source.id, NoteMatch(match, target)) == null) { "Duplicate scoped note" }
                    }
                }
                else -> Unit
            }
        }
        readScopedRecords(file) { type, record ->
            if (type == "message") {
                val data = record["data"] as? JsonObject ?: error("Invalid backup message")
                val sessionId = (data["sessionId"] as? JsonPrimitive)?.contentOrNull
                val chat = sessionId?.let(chats::get)
                if (chat != null && chat.match != LocalMatch.RESTORED) {
                    val message = AppJson.decodeFromJsonElement(MessageEntity.serializer(), data)
                    if (message.isSelectableHistory() && (message.content.isNotBlank() || message.scopedImages() != "[]")) {
                        check(chat.messageIds.add(message.id)) { "Duplicate scoped message" }
                        message.variantGroupId?.let(chat.groupIds::add)
                        chat.messages++
                        if (message.createdAt >= chat.lastMessageAt) {
                            chat.lastMessageAt = message.createdAt
                            chat.lastPreview = InternalMarkupSanitizer.searchableContent(message.content).take(100)
                        }
                    }
                }
            }
        }
        val targetCounts = notes.values.filter { it.match == LocalMatch.CONFLICT }
            .mapNotNull { it.target?.id }.groupingBy { it }.eachCount()
        val replaceableNotes = notes.mapValues { (_, note) ->
            if (note.target?.let { targetCounts[it.id] == 1 } == false) note.copy(target = null) else note
        }
        return Inspection(
            chats,
            replaceableNotes,
            mapOf(
                SelectiveBackupCategory.CHATS to difference(chats.mapValues { it.value.match }, chats.values, sourceFingerprint),
                SelectiveBackupCategory.NOTES to difference(notes.mapValues { it.value.match }, emptyList(), sourceFingerprint, replaceableNotes),
            ).filterValues { it.incoming > 0 },
        )
    }

    private fun localTitles(sql: String): Set<String> =
        db.query(androidx.sqlite.db.SimpleSQLiteQuery(sql)).use { cursor ->
            buildSet {
                while (cursor.moveToNext()) normalizedTitle(cursor.getString(0)).takeIf { it.isNotEmpty() }?.let(::add)
            }
        }

    private fun localNoteTargets(): Map<String, List<String>> =
        db.query(androidx.sqlite.db.SimpleSQLiteQuery("SELECT id, title FROM quick_notes WHERE deleted = 0 ORDER BY id")).use { cursor ->
            val targets = mutableMapOf<String, MutableList<String>>()
            while (cursor.moveToNext()) {
                val title = normalizedTitle(cursor.getString(1))
                if (title.isNotEmpty()) targets.getOrPut(title) { mutableListOf() }.add(cursor.getString(0))
            }
            targets
        }

    private fun normalizedTitle(title: String): String = title.trim().lowercase(java.util.Locale.ROOT)

    private fun difference(
        records: Map<String, LocalMatch>,
        chats: Collection<Chat>,
        sourceFingerprint: String,
        notes: Map<String, NoteMatch> = emptyMap(),
    ): BackupCategoryDifference {
        val digest = BackupRecordDigest()
        digest.add(sourceFingerprint)
        records.forEach { (id, match) -> digest.add("$match:${id.length}:$id") }
        notes.values.mapNotNull { it.target }.forEach { digest.add(AppJson.encodeToString(QuickNoteEntity.serializer(), it)) }
        return BackupCategoryDifference(
            incoming = records.size,
            conflicts = records.count { it.value != LocalMatch.NEW },
            messages = chats.sumOf { if (it.match == LocalMatch.NEW) it.messages else 0 },
            copyable = records.count { it.value == LocalMatch.CONFLICT },
            copyMessages = chats.sumOf { if (it.match == LocalMatch.CONFLICT) it.messages else 0 },
            fingerprint = digest.finish(),
            replaceable = notes.values.count { it.match == LocalMatch.CONFLICT && it.target != null },
        )
    }

}

internal suspend fun readScopedRecords(file: File, consume: suspend (String, JsonObject) -> Unit) {
    val coroutine = currentCoroutineContext()
    file.validatedBackupInput().backupReader().use { reader ->
        while (true) {
            coroutine.ensureActive()
            val line = reader.readLine() ?: break
            if (line.isBlank()) continue
            val record = decodeBackupRecord(line)
            val type = (record["type"] as? JsonPrimitive)?.contentOrNull ?: error("Backup record missing type")
            consume(type, record)
        }
    }
}
