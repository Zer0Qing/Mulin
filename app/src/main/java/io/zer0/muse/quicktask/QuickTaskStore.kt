package io.zer0.muse.quicktask

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.computenode.MaterialSyncDelivery
import io.zer0.muse.data.AtomicFileStore
import io.zer0.muse.tools.reminder.ReminderStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.UUID

private val Context.quickTaskDataStore by preferencesDataStore("quick_tasks")

internal class QuickTaskTemplateFull : IllegalStateException("Task template capacity reached")
internal class QuickTaskTemplateExists : IllegalStateException("A matching task template already exists")

internal class QuickTaskStore(context: Context) {
    private val appContext = context.applicationContext
    private val data = context.applicationContext.quickTaskDataStore
    val library = data.data.map { preferences ->
        preferences[LIBRARY]?.let(QuickTaskLibraryCodec::decode) ?: QuickTaskLibrary()
    }

    suspend fun add(receipt: QuickTaskReceipt, materialId: String? = null): String {
        var selected = receipt.id
        update { library ->
            val (updated, id) = library.saveDraftReceipt(receipt, materialId)
            selected = id
            updated
        }
        return selected
    }

    suspend fun saveMaterial(material: QuickTaskInboxMaterial, generation: Long = ProcessWriteGate.generation) =
        update(generation) { library -> library.receiveMaterial(material) }

    suspend fun captureMaterial(
        input: QuickTaskInput.Content,
        receivedAt: Long,
        generation: Long,
        chatSessionId: String? = null,
    ): QuickTaskInboxMaterial? = stageOriginals(input.originals, generation, requireAll = false) { retained ->
        val entry = QuickTaskInboxMaterial.capture(input, receivedAt, chatSessionId, retained)
        if (entry != null) saveMaterial(entry, generation)
        entry
    }

    suspend fun completeMaterial(
        input: QuickTaskInput.Content,
        source: String,
        missing: Int,
        priorId: String?,
        receivedAt: Long,
        generation: Long,
    ): QuickTaskInboxMaterial = stageOriginals(input.originals, generation, requireAll = true) { retained ->
        val picked = requireNotNull(QuickTaskInboxMaterial.capture(input, receivedAt, files = retained))
        val prior = priorId?.let { id -> requireNotNull(library.first().materials.find { it.id == id }) }
        // 原件和补选内容一次登记，避免占满收件箱后只留下孤立的补选材料。
        val completed = completeMissingMaterial(source, missing, prior, picked)
        saveMaterial(completed, generation)
        completed
    }

    suspend fun importMaterialPackage(review: ReviewedMaterialPackage, generation: Long): MaterialPackageImport =
        stageOriginals(review.originals, generation, requireAll = true) { retained ->
            check(retained == review.material.files)
            var result: MaterialPackageImport? = null
            update(generation) { before ->
                val imported = before.mergeMaterialPackage(review)
                result = imported
                imported.library
            }
            checkNotNull(result)
        }

    suspend fun importSyncedMaterialPackage(
        review: ReviewedMaterialPackage,
        delivery: MaterialSyncDelivery,
        generation: Long,
    ): MaterialSyncImportResult {
        require(review.signerFingerprint == delivery.receipt.sender)
        return stageOriginals<MaterialSyncImportResult>(
            review.originals,
            generation,
            requireAll = true,
            alreadyStored = { if (delivery.id in importedSyncDeliveries()) MaterialSyncImportResult.AlreadyImported else null },
        ) { retained ->
            check(retained == review.material.files)
            var result: MaterialPackageImport? = null
            data.edit { preferences ->
                check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
                val before = preferences[LIBRARY]?.let(QuickTaskLibraryCodec::decode) ?: QuickTaskLibrary()
                val imported = before.mergeMaterialPackage(review)
                val pending = decodePendingSync(preferences[SYNC_PENDING_ACKS])
                preferences[LIBRARY] = QuickTaskLibraryCodec.encode(imported.library)
                preferences[SYNC_IMPORTED] = preferences[SYNC_IMPORTED].orEmpty() + delivery.id
                preferences[SYNC_PENDING_ACKS] = AppJson.encodeToString(pending + delivery)
                result = imported
            }
            MaterialSyncImportResult.Imported(checkNotNull(result))
        }
    }

    suspend fun importedSyncDeliveries(): Set<String> = data.data.first()[SYNC_IMPORTED].orEmpty()

    val syncAcknowledgements = data.data.map { decodePendingSync(it[SYNC_PENDING_ACKS]) }

    suspend fun pendingSyncAcknowledgements(): List<MaterialSyncDelivery> = syncAcknowledgements.first()

    suspend fun confirmSyncAcknowledgement(delivery: MaterialSyncDelivery) {
        data.edit { preferences ->
            val current = decodePendingSync(preferences[SYNC_PENDING_ACKS])
            val remaining = current.filterNot { it.id == delivery.id }
            if (remaining.isEmpty()) {
                preferences.remove(SYNC_PENDING_ACKS)
            } else if (remaining.size != current.size) preferences[SYNC_PENDING_ACKS] = AppJson.encodeToString(remaining)
        }
    }

    private fun decodePendingSync(value: String?): List<MaterialSyncDelivery> =
        value?.let { AppJson.decodeFromString<List<MaterialSyncDelivery>>(it) }.orEmpty()

    private suspend fun <T> stageOriginals(
        originals: List<IncomingInboxFile>,
        generation: Long,
        requireAll: Boolean,
        alreadyStored: suspend () -> T? = { null },
        commit: suspend (List<QuickTaskInboxFile>) -> T,
    ): T = withContext(Dispatchers.IO) {
        materialFiles.withLock {
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
            alreadyStored()?.let { return@withLock it }
            val directory = File(appContext.filesDir, QuickTaskInboxFile.DIRECTORY)
            val previous = library.first()
            val liveNames = previous.materials.flatMapTo(mutableSetOf()) { it.files.map(QuickTaskInboxFile::hash) }
            if (!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation) {
                directory.listFiles().orEmpty().filter {
                    it.isFile && QuickTaskInboxFile.acceptsFileName(it.name) && it.name !in liveNames
                }.forEach { if (!it.delete()) Logger.w("QuickTask", "Could not prune an orphaned material file") }
            }
            var usedBytes = directory.listFiles().orEmpty().filter { it.isFile }.sumOf(File::length)
            val copied = mutableListOf<File>()
            try {
                val retained = originals.mapNotNull { original ->
                    val file = originalFile(original.metadata)
                    val oldLength = if (file.isFile) file.length() else 0L
                    if (oldLength == original.metadata.size.toLong() && quickTaskDigest(file.readBytes()) == original.metadata.hash) {
                        original.metadata
                    } else if (usedBytes - oldLength + original.metadata.size <= QuickTaskInboxFile.STORAGE_BYTES) {
                        check(directory.isDirectory || directory.mkdirs())
                        check(original.bytes.size == original.metadata.size && quickTaskDigest(original.bytes) == original.metadata.hash)
                        AtomicFileStore.writeBytes(file, original.bytes)
                        if (oldLength == 0L) copied += file
                        usedBytes += original.metadata.size - oldLength
                        original.metadata
                    } else {
                        if (requireAll) throw QuickTaskInboxFull()
                        null
                    }
                }
                commit(retained)
            } catch (error: Exception) {
                withContext(NonCancellable) {
                    if (!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation && copied.isNotEmpty()) {
                        try {
                            val referenced = library.first().materials.flatMapTo(mutableSetOf()) { it.files.map(QuickTaskInboxFile::hash) }
                            copied.filterNot { it.name in referenced }.forEach {
                                if (!it.delete()) Logger.w("QuickTask", "Could not clean up a staged material file")
                            }
                        } catch (cleanup: Exception) {
                            Logger.w("QuickTask", "Could not verify staged material references (${cleanup.javaClass.simpleName})")
                        }
                    }
                }
                throw error
            }
        }
    }

    suspend fun openOrAddMaterialReceipt(receipt: QuickTaskReceipt, materialId: String): String {
        var selected = receipt.id
        update { library ->
            val (updated, id) = library.openOrAddMaterialReceipt(receipt, materialId)
            selected = id
            updated
        }
        return selected
    }

    suspend fun saveReviewedCard(review: NativeTaskCardReview, seenRevision: String?, generation: Long): NativeTaskDestination {
        var destination: NativeTaskDestination? = null
        update(generation) { library ->
            val (updated, target) = review.save(library, seenRevision, System.currentTimeMillis())
            destination = target
            updated
        }
        return checkNotNull(destination)
    }

    suspend fun removeMaterial(id: String) = withContext(Dispatchers.IO) {
        materialFiles.withLock {
            val generation = ProcessWriteGate.generation
            val removed = library.first().materials.firstOrNull { it.id == id } ?: return@withLock
            update(generation) { current ->
                current.copy(
                    materials = current.materials.filterNot { it.id == id },
                    receipts = current.receipts.map { if (it.materialId == id) it.copy(materialId = null) else it },
                )
            }
            val referenced = library.first().materials.flatMapTo(mutableSetOf()) { it.files.map(QuickTaskInboxFile::hash) }
            if (!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation) {
                removed.files.filterNot { it.hash in referenced }.forEach {
                    val file = originalFile(it)
                    if (file.isFile && !file.delete()) Logger.w("QuickTask", "Could not remove an unreferenced material file")
                }
            }
        }
    }

    suspend fun readableOriginal(materialId: String, original: QuickTaskInboxFile): File? = checkedOriginal(materialId, original)?.first

    /** 只核对本机是否还留着这份原件副本（存在且大小一致），不读取内容。 */
    suspend fun hasOriginalCopy(materialId: String, original: QuickTaskInboxFile): Boolean = withContext(Dispatchers.IO) {
        materialFiles.withLock {
            if (ProcessWriteGate.restoring ||
                library.first().materials.none { it.id == materialId && original in it.files }
            ) return@withLock false
            val file = originalFile(original)
            file.isFile && file.length() == original.size.toLong()
        }
    }

    suspend fun readableOriginalBytes(materialId: String, original: QuickTaskInboxFile): ByteArray? =
        checkedOriginal(materialId, original)?.second

    suspend fun saveOriginalIndex(materialId: String, original: QuickTaskInboxFile, indexed: QuickTaskInboxFile, generation: Long) =
        update(generation) { current ->
            require(indexed.hash == original.hash && indexed.mime == original.mime && indexed.size == original.size)
            require(indexed.excerptsIndexed && indexed.isValid)
            val material = checkNotNull(current.materials.firstOrNull { it.id == materialId && original in it.files })
            val updated = material.copy(files = material.files.map { if (it == original) it.withSourceIndex(indexed) else it })
            current.copy(materials = current.materials.map { if (it.id == materialId) updated else it })
        }

    private suspend fun checkedOriginal(materialId: String, original: QuickTaskInboxFile): Pair<File, ByteArray>? = withContext(
        Dispatchers.IO,
    ) {
        materialFiles.withLock {
            if (ProcessWriteGate.restoring || library.first().materials.none { it.id == materialId && original in it.files }) {
                return@withLock null
            }
            val file = originalFile(original)
            if (!file.isFile || file.length() != original.size.toLong()) return@withLock null
            val bytes = file.readBytes()
            if (quickTaskDigest(bytes) != original.hash) return@withLock null
            file to bytes
        }
    }

    private fun originalFile(original: QuickTaskInboxFile): File {
        require(original.isValid)
        return File(File(appContext.filesDir, QuickTaskInboxFile.DIRECTORY), original.hash)
    }

    suspend fun addApprovedLiveChecklist(receipt: QuickTaskReceipt, generation: Long, source: QuickTaskInboxMaterial? = null) =
        update(generation) { library ->
            if (library.receipts.any { it.id == receipt.id }) {
                library
            } else {
                check(library.receipts.size < MAX_RECEIPTS)
                val linked = source?.takeIf { library.materials.size < MAX_MATERIALS || library.materials.any { row -> row.id == it.id } }
                val current = if (linked == null) library else library.receiveMaterial(linked)
                current.copy(receipts = listOf(receipt.copy(materialId = linked?.id)) + current.receipts)
            }
        }

    suspend fun change(id: String, generation: Long = ProcessWriteGate.generation, change: (QuickTaskReceipt) -> QuickTaskReceipt) =
        update(generation) { library ->
            check(library.receipts.any { it.id == id })
            library.copy(receipts = library.receipts.map { if (it.id == id) change(it) else it })
        }

    suspend fun remove(id: String) = update { library ->
        library.copy(receipts = library.receipts.filterNot { it.id == id })
    }

    suspend fun saveTemplate(name: String, action: QuickTaskAction, options: QuickTaskTemplateOptions): QuickTaskTemplate {
        val title = name.trim().take(MAX_NAME)
        require(title.isNotEmpty())
        val candidate = QuickTaskTemplate(UUID.randomUUID().toString(), title, action, options)
        var saved = candidate
        update { library ->
            val existing = library.templates.firstOrNull { it.name == title && it.action == action && it.options == options }
            if (existing != null) {
                saved = existing
                library
            } else {
                if (library.templates.size >= MAX_TEMPLATES) throw QuickTaskTemplateFull()
                library.copy(templates = listOf(candidate) + library.templates)
            }
        }
        return saved
    }

    suspend fun editTemplate(expected: QuickTaskTemplate, name: String, options: QuickTaskTemplateOptions): QuickTaskTemplate {
        val title = name.trim().take(MAX_NAME)
        require(title.isNotEmpty())
        val edited = expected.copy(name = title, options = options)
        update { library ->
            check(library.templates.any { it == expected })
            if (library.templates.any { it.id != expected.id && it.name == title && it.action == edited.action && it.options == options }) {
                throw QuickTaskTemplateExists()
            }
            library.copy(templates = library.templates.map { if (it.id == expected.id) edited else it })
        }
        return edited
    }

    suspend fun removeTemplate(id: String) = update { library ->
        library.copy(
            templates = library.templates.filterNot { it.id == id },
            widgetTemplateId = library.widgetTemplateId.takeUnless { it == id },
        )
    }

    suspend fun setCalendarLead(minutes: Int?) = update { library ->
        require(minutes == null || minutes in QuickTaskDrafts.reminderOptions)
        library.copy(calendarLead = minutes)
    }

    suspend fun setWidgetTemplate(id: String?) = update { library ->
        check(id == null || library.templates.any { it.id == id })
        library.copy(widgetTemplateId = id)
    }

    suspend fun backupSnapshot(): String = encodeSnapshot(library.first())

    suspend fun reconcileReminders() = withContext(Dispatchers.IO) {
        val live = library.first().receipts.filter { it.reminderAt != null && !it.reminderNeedsReview && !it.reminderCancelled }
            .mapTo(mutableSetOf(), QuickTaskReceipt::id)
        ReminderStore(appContext).removeOrphanedQuickTasks(live)
    }

    internal suspend fun restoreLocalLibrary(previous: String?) {
        data.edit { prefs ->
            if (previous == null) prefs.remove(LIBRARY) else prefs[LIBRARY] = previous
        }
    }

    suspend fun restoreSnapshot(
        raw: String,
        merge: Boolean,
        recovery: Boolean = false,
        beforeMerge: (String?) -> Unit = {},
        resolveImportedSession: (String) -> String? = { null },
    ): QuickTaskLibrary {
        val snapshot = decodeSnapshot(raw)
        val decoded = if (merge) snapshot.remapMaterialSessions(resolveImportedSession) else snapshot
        val imported = if (recovery) {
            decoded
        } else {
            decoded.copy(
                receipts = decoded.receipts.map { receipt ->
                    receipt.copy(reminderNeedsReview = receipt.reminderAt != null)
                },
            )
        }
        data.edit { preferences ->
            val existing = preferences[LIBRARY]?.let(QuickTaskLibraryCodec::decode) ?: QuickTaskLibrary()
            val restored = if (merge) mergeLibraries(existing, imported) else imported
            val encoded = QuickTaskLibraryCodec.encode(restored)
            if (merge) beforeMerge(preferences[LIBRARY])
            preferences[LIBRARY] = encoded
        }
        return imported
    }

    private suspend fun update(generation: Long = ProcessWriteGate.generation, change: (QuickTaskLibrary) -> QuickTaskLibrary) {
        data.edit { preferences ->
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
            val before = preferences[LIBRARY]?.let(QuickTaskLibraryCodec::decode) ?: QuickTaskLibrary()
            preferences[LIBRARY] = QuickTaskLibraryCodec.encode(change(before))
        }
    }

    companion object {
        const val MAX_NAME = 48
        const val MAX_RECEIPTS = 100
        const val MAX_MATERIALS = 45
        internal const val MAX_TEMPLATES = 50
        const val BACKUP_RECORD = "quick_tasks.json"
        private const val MAX_SNAPSHOT_CHARS = 4_000_000
        private val LIBRARY = stringPreferencesKey("library")
        private val SYNC_IMPORTED = stringSetPreferencesKey("sync_imported_deliveries")
        private val SYNC_PENDING_ACKS = stringPreferencesKey("sync_pending_acknowledgements")
        private val materialFiles = Mutex()
        private val safeId = Regex("^[A-Za-z0-9_-]{1,64}$")

        internal fun encodeSnapshot(library: QuickTaskLibrary): String {
            val snapshot = QuickTaskLibraryCodec.encode(library)
            if (snapshot.length <= MAX_SNAPSHOT_CHARS) return snapshot

            // Source indexes can be rebuilt from the originals when the backup reaches its size limit.
            val materials = library.materials.map { material ->
                material.copy(
                    files = material.files.map { file ->
                        file.copy(excerpts = emptyList(), excerptsTruncated = false, pdfPageCount = null, excerptsIndexed = false)
                    },
                )
            }
            return QuickTaskLibraryCodec.encode(library.copy(materials = materials))
        }

        fun decodeSnapshot(raw: String): QuickTaskLibrary {
            require(raw.length <= MAX_SNAPSHOT_CHARS)
            val library = QuickTaskLibraryCodec.decode(raw)
            require(library.receipts.size <= MAX_RECEIPTS && library.templates.size <= MAX_TEMPLATES)
            require(library.materials.size <= MAX_MATERIALS && library.materials.all(QuickTaskInboxMaterial::isValid))
            require(materialBytes(library.materials) <= QuickTaskInboxFile.STORAGE_BYTES)
            val materialIds = library.materials.map(QuickTaskInboxMaterial::id).toSet()
            require(materialIds.size == library.materials.size)
            require(library.receipts.map { it.id }.distinct().size == library.receipts.size)
            require(library.templates.map { it.id }.distinct().size == library.templates.size)
            require(
                library.receipts.all {
                    safeId.matches(it.id) && it.source.length <= QuickTaskDrafts.SOURCE_LIMIT &&
                        (it.materialId == null || it.materialId in materialIds)
                },
            )
            require(library.templates.all { safeId.matches(it.id) && it.name.isNotBlank() && it.name.length <= MAX_NAME })
            require(library.calendarLead == null || library.calendarLead in QuickTaskDrafts.reminderOptions)
            return library.copy(widgetTemplateId = library.widgetTemplateId?.takeIf { id -> library.templates.any { it.id == id } })
        }

        internal fun mergeLibraries(current: QuickTaskLibrary, imported: QuickTaskLibrary): QuickTaskLibrary {
            val byId = current.receipts.associateBy(QuickTaskReceipt::id)
            val incoming = imported.receipts.map { row ->
                val saved = byId[row.id]
                saved?.takeIf { it.copy(reminderNeedsReview = row.reminderNeedsReview) == row } ?: row
            }
            val receipts = mergeRows(current.receipts, incoming, QuickTaskReceipt::id) { row, sourceId ->
                val body = AppJson.encodeToString(QuickTaskReceipt.serializer(), row)
                row.copy(id = copyId(sourceId, body))
            }
            val templates = mergeRows(current.templates, imported.templates, QuickTaskTemplate::id) { row, sourceId ->
                val body = AppJson.encodeToString(QuickTaskTemplate.serializer(), row)
                row.copy(id = copyId(sourceId, body))
            }
            require(receipts.size <= MAX_RECEIPTS && templates.size <= MAX_TEMPLATES)
            val importedById = imported.materials.associateBy(QuickTaskInboxMaterial::id)
            val materials = (current.materials + imported.materials).distinctBy(QuickTaskInboxMaterial::id).map { saved ->
                importedById[saved.id]?.let { mergeMaterialEvidence(saved, it) } ?: saved
            }
            require(materials.size <= MAX_MATERIALS)
            require(materialBytes(materials) <= QuickTaskInboxFile.STORAGE_BYTES)
            return current.copy(
                receipts = receipts,
                templates = templates,
                calendarLead = current.calendarLead ?: imported.calendarLead,
                materials = materials,
            )
        }

        private fun materialBytes(materials: List<QuickTaskInboxMaterial>): Long =
            materials.flatMap(QuickTaskInboxMaterial::files).distinctBy(QuickTaskInboxFile::hash).sumOf { it.size.toLong() }

        private fun <T> mergeRows(current: List<T>, imported: List<T>, id: (T) -> String, copy: (T, String) -> T): List<T> {
            val rows = current.associateByTo(linkedMapOf(), id)
            for (row in imported) {
                val sourceId = id(row)
                val existing = rows[sourceId]
                if (existing == row) continue
                val next = if (existing == null) row else copy(row, sourceId)
                rows.putIfAbsent(id(next), next)
            }
            return rows.values.toList()
        }

        private fun copyId(sourceId: String, payload: String): String =
            UUID.nameUUIDFromBytes("quick-task-import:$sourceId:$payload".toByteArray(StandardCharsets.UTF_8)).toString()
    }
}
