package io.zer0.muse.knowledge.retrieval

import android.util.AtomicFile
import androidx.room.withTransaction
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.AppJson
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.SettingsStoreContextHolder
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

private const val ACCESS_FIELD = "assistantLookup"

internal fun withAssistantLookup(metadata: String, enabled: Boolean): String {
    val fields = (AppJson.parseToJsonElement(metadata) as? JsonObject)?.toMutableMap()
        ?: error("Invalid knowledge document metadata")
    fields[ACCESS_FIELD] = JsonPrimitive(enabled)
    return JsonObject(fields).toString()
}

internal fun KnowledgeDocEntity.allowsAssistantLookup(): Boolean {
    if (isInternal) return true
    if (ProcessWriteGate.restoring) return false
    val fields = try {
        AppJson.parseToJsonElement(metadataJson) as? JsonObject ?: return false
    } catch (_: IllegalArgumentException) {
        return false
    }
    val setting = fields[ACCESS_FIELD]
    return (setting == null || (setting as? JsonPrimitive)?.booleanOrNull == true) &&
        !Ui107LocalKnowledgeRevocations.denies(this)
}

internal suspend fun saveAssistantLookup(
    database: MuseDb,
    original: KnowledgeDocEntity,
    enabled: Boolean,
    generation: Long,
): KnowledgeDocEntity? = withContext(Dispatchers.IO) {
    database.withTransaction {
        if (ProcessWriteGate.restoring || generation != ProcessWriteGate.generation) return@withTransaction null
        val dao = database.knowledgeDocDao()
        val current = dao.getLibraryDocument(original.id) ?: return@withTransaction null
        if (current.kbId != original.kbId || current.createdAt != original.createdAt ||
            current.metadataJson != original.metadataJson || database.knowledgeBaseDao().getById(current.kbId) == null
        ) return@withTransaction null
        val metadata = withAssistantLookup(current.metadataJson, enabled)
        // Persist denial before publishing the change, so restoring an older database cannot reopen access.
        Ui107LocalKnowledgeRevocations.setDenied(current, !enabled)
        // Permission edits leave the body revision and its reading anchors intact.
        val updated = dao.updateMetadata(current.id, metadata, current.updatedAt) == 1
        current.copy(metadataJson = metadata).takeIf { updated }
    }
}

private object Ui107LocalKnowledgeRevocations {
    private val lock = Any()
    private var cached: Set<String>? = null

    private fun key(doc: KnowledgeDocEntity): String = Hashing.sha256Hex("${doc.kbId}\u0000${doc.id}\u0000${doc.createdAt}")

    private fun file(): AtomicFile? = SettingsStoreContextHolder.applicationContext?.let {
        AtomicFile(File(it.noBackupFilesDir, "knowledge-assistant-revocations-v1"))
    }

    private fun read(file: AtomicFile): Set<String> = cached ?: run {
        val keys = if (file.baseFile.exists() || File(file.baseFile.path + ".bak").exists()) {
            file.readFully().decodeToString().lineSequence().filter(String::isNotEmpty).toSet()
        } else {
            emptySet()
        }
        check(keys.all { it.length == 64 && it.all { digit -> digit in '0'..'9' || digit in 'a'..'f' } })
        keys.also { cached = it }
    }

    fun denies(doc: KnowledgeDocEntity): Boolean = synchronized(lock) {
        val file = file() ?: return@synchronized false
        try {
            key(doc) in read(file)
        } catch (_: IOException) {
            Logger.w("KnowledgeAccess", "Could not read local knowledge restrictions")
            true
        } catch (_: IllegalStateException) {
            Logger.w("KnowledgeAccess", "Invalid local knowledge restrictions")
            true
        }
    }

    fun setDenied(doc: KnowledgeDocEntity, denied: Boolean) = synchronized(lock) {
        val file = checkNotNull(file())
        val previous = read(file)
        val key = key(doc)
        val next = if (denied) previous + key else previous - key
        if (next == previous) return@synchronized
        val stream = file.startWrite()
        try {
            stream.write(next.sorted().joinToString("\n").encodeToByteArray())
            file.finishWrite(stream)
            cached = next
        } catch (error: IOException) {
            file.failWrite(stream)
            throw error
        }
    }
}
