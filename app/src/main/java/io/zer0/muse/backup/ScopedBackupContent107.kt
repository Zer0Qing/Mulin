package io.zer0.muse.backup

import androidx.room.withTransaction
import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.memory.fact.FactDb
import io.zer0.memory.fact.FactEntity
import io.zer0.memory.fact.FactFtsManager
import io.zer0.memory.fact.FactStore
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.knowledge.KnowledgeBaseEntity
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.rag.SessionAttachment
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import java.io.File
import java.time.LocalDateTime
import java.util.Locale

internal val scopedPreferencesSerializer = MapSerializer(String.serializer(), String.serializer())

internal fun Map<String, String>.portableAppearance(): Map<String, String> = filter { (key, value) ->
    when (key) {
        "theme_mode" -> value in setOf("system", "light", "dark")
        "font_size_scale" -> value in setOf("small", "medium", "large", "xlarge") ||
            value.toFloatOrNull()?.let { it in 0.8f..1.6f } == true
        else -> false
    }
}

internal fun AssistantEntity.portableProfile() = AssistantEntity(
    id = id,
    name = name,
    summary = summary,
    enabled = false,
    createdAt = createdAt,
    updatedAt = updatedAt,
    memoryEnabled = false,
    enablePinnedInjection = false,
    enableRecentChatsReference = false,
    allowGroupChat = false,
)

internal fun KnowledgeDocEntity.isScopedLibraryText(): Boolean =
    id.isNotBlank() && !id.startsWith(SessionAttachment.DOC_ID_PREFIX) && !isInternal && filePath.isBlank() &&
        fileType.lowercase(Locale.ROOT) in setOf("", "txt", "md", "markdown") &&
        content.isNotBlank() && content.length <= 300_000 && !content.hasDeviceReference()

internal fun KnowledgeDocEntity.portableLibraryText() = KnowledgeDocEntity(
    id = id, kbId = kbId, title = title, content = content, fileType = fileType,
    createdAt = createdAt, updatedAt = updatedAt,
)

internal fun KnowledgeBaseEntity.portableLibrary() = KnowledgeBaseEntity(
    id = id, name = name, description = description, createdAt = createdAt, updatedAt = updatedAt,
)

internal fun FactEntity.isScopedMemory(): Boolean =
    scope == "main" && spaceId == "default" && source in setOf("user_explicit", "imported") &&
        sessionId == null && evidenceMessageId == null && projectionId == null &&
        supersedesId == null && mergedIntoId == null && resolvedById == null && conflictWithId == null &&
        conflictStatus == "none" && suppressedAt == null && expiresAt == null &&
        fact.isNotBlank() && fact.length <= 16_000 && !fact.hasDeviceReference()

internal fun String.hasDeviceReference(): Boolean = contains("file://", ignoreCase = true) || contains("content://", ignoreCase = true)

internal fun FactEntity.portableMemory() = FactEntity(
    fact = fact, createdAt = createdAt, source = "imported", importance = importance.coerceIn(0, 2),
)

internal class ScopedBackupContent(
    private val db: MuseDb,
    private val facts: FactDb,
    private val settings: SettingsRepository,
) {
    private enum class Match { NEW, CONFLICT, RESTORED }

    private data class Entry(
        val id: String,
        val match: Match,
        val localFingerprint: String = "",
        val copy: Boolean = false,
        val replace: Boolean = false,
        val targetId: String? = null,
        val write: suspend (Boolean, Boolean, (String) -> String) -> Int,
    )

    private data class Plan(
        val entries: List<Entry>,
        val difference: BackupCategoryDifference,
        val writeTogether: (suspend (SelectiveRestore) -> Int)? = null,
    ) {
        suspend fun apply(selection: SelectiveRestore, title: (String) -> String): Int =
            writeTogether?.invoke(selection) ?: entries.sumScoped { entry ->
                when (entry.match) {
                    Match.NEW -> entry.write(false, false, title)
                    Match.CONFLICT -> when {
                        selection.useBackup && entry.replace -> entry.write(false, true, title)
                        selection.keepBoth && entry.copy -> entry.write(true, false, title)
                        else -> 0
                    }
                    Match.RESTORED -> 0
                }
            }
    }

    suspend fun preview(file: File, requested: Set<SelectiveBackupCategory>): Map<SelectiveBackupCategory, BackupCategoryDifference> =
        plans(file, requested).mapValues { it.value.difference }.filterValues { it.incoming > 0 }

    suspend fun restore(
        file: File,
        selection: SelectiveRestore,
        copyTitle: (String) -> String,
    ): BackupImportSummary {
        suspend fun apply(): BackupImportSummary {
            val types = selection.categories.keys
            val plans = plans(file, types.filterNot(::isHistoryScope).toSet())
            if (plans.any { (type, plan) -> selection.categories[type] != plan.difference }) throw BackupRestoreChanged()
            val history = selection.categories.filterKeys(::isHistoryScope)
            val summary = if (history.values.any { it.canApply(selection.keepBoth, selection.useBackup) }) {
                SelectiveBackupRestore(db).restore(file, selection.copy(categories = history), copyTitle)
            } else {
                if (history.isNotEmpty()) {
                    val reviewed = SelectiveBackupRestore(db).preview(file)
                    if (history.any { (type, difference) -> reviewed[type] != difference }) throw BackupRestoreChanged()
                }
                BackupImportSummary(mode = BackupImportMode.MERGE)
            }
            return summary.copy(
                assistants = plans[SelectiveBackupCategory.ASSISTANTS]?.apply(selection, copyTitle) ?: 0,
                knowledgeDocs = plans[SelectiveBackupCategory.LIBRARIES]?.apply(selection, copyTitle) ?: 0,
                settingsKeys = plans[SelectiveBackupCategory.PREFERENCES]?.apply(selection, copyTitle) ?: 0,
                scopedMemories = plans[SelectiveBackupCategory.MEMORY]?.apply(selection, copyTitle) ?: 0,
            )
        }
        return when (selection.categories.keys.singleOrNull()) {
            SelectiveBackupCategory.MEMORY -> facts.withTransaction { apply() }
            SelectiveBackupCategory.PREFERENCES -> settings.withExclusiveLocalWrites { apply() }
            else -> db.withTransaction { apply() }
        }
    }

    private suspend fun plans(file: File, requested: Set<SelectiveBackupCategory>): Map<SelectiveBackupCategory, Plan> {
        if (requested.isEmpty()) return emptyMap()
        val drafts = requested.associateWith { mutableListOf<JsonObject>() }
        val owners = requested.flatMap { category -> category.recordTypes.map { it to category } }.toMap()
        var bytes = 0L
        readScopedRecords(file) { type, record ->
            val category = owners[type]
            if (category != null) {
                bytes += record.toString().length
                check(bytes <= MAX_BUFFERED_RECORD_CHARS) { "Scoped content exceeds the restore budget" }
                drafts.getValue(category).add(record)
            }
        }
        val sourceDigest = file.validatedBackupInput().use { Hashing.sha256Hex(it) }
        return drafts.mapValues { (category, rows) ->
            if (category == SelectiveBackupCategory.PREFERENCES) return@mapValues preferences(rows, sourceDigest)
            val entries = when (category) {
                SelectiveBackupCategory.LIBRARIES -> libraries(rows)
                SelectiveBackupCategory.ASSISTANTS -> assistants(rows)
                SelectiveBackupCategory.MEMORY -> memories(rows)
                SelectiveBackupCategory.PREFERENCES -> emptyList()
                SelectiveBackupCategory.CHATS, SelectiveBackupCategory.NOTES -> error("History uses the streaming restore")
            }
            val targetCounts = entries.mapNotNull { it.targetId }.groupingBy { it }.eachCount()
            val uniqueTargets = entries.map { entry ->
                if (entry.targetId?.let { targetCounts[it] == 1 } == false) entry.copy(replace = false) else entry
            }
            check(uniqueTargets.map { it.id }.toSet().size == uniqueTargets.size) { "Duplicate scoped entry" }
            val digest = BackupRecordDigest()
            digest.add(sourceDigest)
            uniqueTargets.forEach { digest.add(listOf(it.id, it.match, it.localFingerprint, it.copy, it.replace).joinToString("|")) }
            Plan(uniqueTargets, BackupCategoryDifference(
                incoming = uniqueTargets.size,
                conflicts = uniqueTargets.count { it.match != Match.NEW },
                messages = 0,
                copyable = uniqueTargets.count { it.copy },
                copyMessages = 0,
                fingerprint = digest.finish(),
                replaceable = uniqueTargets.count { it.replace },
            ))
        }
    }

    private suspend fun assistants(records: List<JsonObject>): List<Entry> {
        if (records.isEmpty()) return emptyList()
        val dao = db.assistantDao()
        val local = dao.getAll()
        return records.map { it.decode(AssistantEntity.serializer()) }
            .filter { it.id.isNotBlank() && it.name.isNotBlank() && it.id.length <= 256 }
            .map { row ->
                val copyId = selectiveRestoreId("assistant", row.id)
                val exact = local.firstOrNull { it.id == row.id }
                val named = local.filter { normalize(it.name) == normalize(row.name) }
                val target = exact ?: named.singleOrNull()
                val saved = local.firstOrNull { it.id == copyId }
                val match = when {
                    saved != null -> Match.RESTORED
                    exact != null || named.isNotEmpty() || row.id == "default" -> Match.CONFLICT
                    else -> Match.NEW
                }
                Entry(row.id, match, target?.let { AppJson.encodeToString(AssistantEntity.serializer(), it) }.orEmpty(),
                    copy = match == Match.CONFLICT && row.id != "default",
                    replace = match == Match.CONFLICT && target != null,
                    targetId = target?.id?.takeIf { match == Match.CONFLICT },
                ) { copy, replace, title ->
                    if (replace) {
                        val current = checkNotNull(target)
                        dao.upsert(current.copy(name = row.name, summary = row.summary, updatedAt = row.updatedAt))
                    } else {
                        val profile = row.portableProfile().copy(id = copyId, name = if (copy) title(row.name) else row.name)
                        check(dao.insertIgnore(profile) != -1L) { "Scoped assistant ID already exists" }
                    }
                    1
                }
            }
    }

    private suspend fun libraries(records: List<JsonObject>): List<Entry> {
        if (records.isEmpty()) return emptyList()
        val dao = db.knowledgeBaseDao()
        val local = dao.getAll()
        val docs = records.filter { (it["type"] as? JsonPrimitive)?.contentOrNull == "knowledgeDoc" }
            .map { it.decode(KnowledgeDocEntity.serializer()) }.filter(KnowledgeDocEntity::isScopedLibraryText)
        check(docs.map { it.id }.toSet().size == docs.size) { "Duplicate scoped document" }
        val byLibrary = docs.groupBy(KnowledgeDocEntity::kbId)
        return records.filter { (it["type"] as? JsonPrimitive)?.contentOrNull == "knowledgeBase" }
            .map { it.decode(KnowledgeBaseEntity.serializer()) }.filter { it.id.isNotBlank() && it.name.isNotBlank() }
            .filter { it.id in byLibrary }
            .map { library ->
                val documents = byLibrary.getValue(library.id)
                val id = selectiveRestoreId("library", library.id)
                val match = when {
                    local.any { it.id == id } -> Match.RESTORED
                    local.any { it.id == library.id || normalize(it.name) == normalize(library.name) } -> Match.CONFLICT
                    else -> Match.NEW
                }
                val localMatches = local.filter { it.id in setOf(id, library.id) || normalize(it.name) == normalize(library.name) }
                val fingerprint = localMatches.joinToString("|") { "${it.id}:${it.updatedAt}:${it.docCount}" }
                Entry(library.id, match, fingerprint, copy = match == Match.CONFLICT) { copy, _, title ->
                    check(dao.getById(id) == null) { "Scoped library ID already exists" }
                    dao.upsert(library.portableLibrary().copy(id = id, name = if (copy) title(library.name) else library.name))
                    for (document in documents) {
                        val docId = selectiveRestoreId("document", document.id)
                        check(db.knowledgeDocDao().getById(docId) == null && db.knowledgeV2Dao().getDoc(docId) == null) {
                            "Scoped document ID already exists"
                        }
                        db.knowledgeDocDao().upsert(document.portableLibraryText().copy(id = docId, kbId = id))
                    }
                    documents.size
                }
            }
    }

    private suspend fun memories(records: List<JsonObject>): List<Entry> {
        if (records.isEmpty()) return emptyList()
        val dao = facts.factDao()
        val local = dao.getByScopeAndSpace("main", "default").map { normalize(it.fact) }.toSet()
        val tombstones = facts.factTombstoneDao().getAllNormalizedFacts()
        return records.map { it.decode(FactEntity.serializer()) }.filter(FactEntity::isScopedMemory)
            .distinctBy { normalize(it.fact) }
            .map { row ->
                val key = normalize(row.fact)
                val blocked = tombstones.any { it.isNotBlank() && FactStore.matchesTombstone(row.fact, it) }
                Entry(key, if (blocked || key in local) Match.RESTORED else Match.NEW) { _, _, _ ->
                    val restored = row.portableMemory().copy(createdAt = LocalDateTime.now().toString())
                    val id = dao.insert(restored)
                    dao.insertFts(id, FactFtsManager.toNgram(restored.fact))
                    1
                }
            }
    }

    private suspend fun preferences(records: List<JsonObject>, sourceDigest: String): Plan {
        val incoming = linkedMapOf<String, String>()
        for (record in records) {
            for ((key, value) in record.decode(scopedPreferencesSerializer).portableAppearance()) {
                check(incoming.put(key, value) == null) { "Duplicate scoped preference" }
            }
        }
        val local = if (incoming.isEmpty()) emptyMap() else settings.exportSettingsSnapshot().portableAppearance()
        val entries = incoming.map { (key, value) ->
            val prior = local[key]
            val match = when (prior) {
                null -> Match.NEW
                value -> Match.RESTORED
                else -> Match.CONFLICT
            }
            Entry(key, match, prior.orEmpty(), replace = match == Match.CONFLICT) { _, _, _ -> 0 }
        }
        val digest = BackupRecordDigest()
        digest.add(sourceDigest)
        entries.forEach { digest.add(listOf(it.id, it.match, it.localFingerprint).joinToString("|")) }
        val difference = BackupCategoryDifference(
            incoming = entries.size, conflicts = entries.count { it.match != Match.NEW },
            messages = 0, copyable = 0, copyMessages = 0, fingerprint = digest.finish(),
            replaceable = entries.count { it.replace },
        )
        return Plan(entries, difference) { selection ->
            val selected = incoming.filter { (key, value) ->
                local[key] == null || selection.useBackup && local[key] != value
            }
            settings.restoreSettingsSnapshot(selected)
            selected.size
        }
    }

    private fun <T> JsonObject.decode(serializer: KSerializer<T>): T =
        AppJson.decodeFromJsonElement(serializer, getValue("data"))

    private fun normalize(text: String): String = text.trim().lowercase(Locale.ROOT)

    private companion object {
        fun isHistoryScope(category: SelectiveBackupCategory): Boolean =
            category == SelectiveBackupCategory.CHATS || category == SelectiveBackupCategory.NOTES

        suspend fun <T> List<T>.sumScoped(action: suspend (T) -> Int): Int {
            var count = 0
            for (item in this) count += action(item)
            return count
        }
    }
}
