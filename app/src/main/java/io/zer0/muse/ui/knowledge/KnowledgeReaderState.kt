package io.zer0.muse.ui.knowledge

import android.content.Context
import android.util.AtomicFile
import androidx.room.withTransaction
import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.knowledge.ingest.KnowledgeImportService
import io.zer0.muse.rag.hasCompleteStoredBody
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File

private const val MAX_READER_BLOB_BYTES = 8L * 1024 * 1024
private val readerContentHash = Regex("[a-f0-9]{64}")

@Serializable
internal enum class KnowledgeReaderTypeSize { SMALL, STANDARD, LARGE }

@Serializable
internal enum class KnowledgeReaderMarkKind { HIGHLIGHT, NOTE, FAVORITE }

@Serializable
internal data class KnowledgeReaderMark(
    val start: Int,
    val end: Int,
    val kind: KnowledgeReaderMarkKind,
    val note: String = "",
    /** 选区所在段落的摘要；原件改版后段落对不上就不能把旧标注写回去。 */
    val paragraphDigest: String = "",
) {
    fun sameAnchor(other: KnowledgeReaderMark) = start == other.start && end == other.end && kind == other.kind
}

@Serializable
internal data class KnowledgeReaderRecord(
    val version: String,
    val position: Int = 0,
    val marks: List<KnowledgeReaderMark> = emptyList(),
) {
    fun save(mark: KnowledgeReaderMark): KnowledgeReaderRecord =
        copy(marks = (marks.filterNot { it.sameAnchor(mark) } + mark).sortedBy(KnowledgeReaderMark::start))

    fun remove(mark: KnowledgeReaderMark): KnowledgeReaderRecord =
        copy(marks = marks.filterNot { it.sameAnchor(mark) })
}

internal data class KnowledgeReaderSource(
    val document: KnowledgeDocEntity,
    val version: String,
    val generation: Long,
    val originalText: String,
    val completeBody: Boolean,
) {
    val storageKey = Hashing.sha256Hex(AppJson.encodeToString(listOf(document.id, document.kbId, document.createdAt.toString())))
}

internal suspend fun readKnowledgeReaderSource(
    database: MuseDb,
    documentId: String,
    context: Context? = null,
): KnowledgeReaderSource? {
    val generation = ProcessWriteGate.generation
    if (ProcessWriteGate.restoring) return null
    val source = database.withTransaction {
        val document = database.knowledgeDocDao().getLibraryDocument(documentId) ?: return@withTransaction null
        if (database.knowledgeBaseDao().getById(document.kbId) == null) return@withTransaction null
        val revisions = database.knowledgeV2Dao()
        val mirror = revisions.getDoc(documentId)
        if (mirror != null && (mirror.ownerId != document.kbId || mirror.ownerType != "UserLibrary")) {
            return@withTransaction null
        }
        val revision = mirror?.let { revisions.getRevision(it.currentRevisionId) }
            ?.takeIf { it.docId == documentId && document.contentHash.isNotBlank() && it.contentHash == document.contentHash }
        val epoch = revisions.getLatestEpoch()?.epochId.orEmpty()
        val lineage = mirror?.currentRevisionId.orEmpty().ifEmpty { document.updatedAt.toString() }
        val version = knowledgeReaderVersion(document, epoch, lineage)
        val source = KnowledgeReaderSource(document, version, generation, document.content, document.hasCompleteStoredBody())
        source to revision
    } ?: return null
    val (current, revision) = source
    val fullText = if (context != null && !current.completeBody && revision != null) {
        withContext(Dispatchers.IO) {
            val hash = current.document.contentHash
            val inline = revision.fullContent.takeIf { it.isNotEmpty() && Hashing.sha256Hex(it) == hash }
            inline ?: revision.blobRef.takeIf { it == hash && it.matches(readerContentHash) }?.let { blob ->
                val file = File(KnowledgeImportService.sourceDirectory(context), blob)
                if (file.length() !in 1L..MAX_READER_BLOB_BYTES) return@let null
                resultOf { file.readText().takeIf { Hashing.sha256Hex(it) == hash } }
                    .onError { _, error -> Logger.w("KnowledgeReader", "Could not read the retained document body", error) }
                    .getOrNull()
            }
        }
    } else {
        null
    }
    if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return null
    return if (fullText == null) current else current.copy(originalText = fullText, completeBody = true)
}

internal fun knowledgeReaderVersion(document: KnowledgeDocEntity, epoch: String, lineage: String): String =
    Hashing.sha256Hex(AppJson.encodeToString(listOf(
        epoch, lineage, document.id, document.kbId, document.createdAt.toString(), document.filePath,
        document.contentHash, Hashing.sha256Hex(document.content), document.fileType,
    )))

internal class KnowledgeReaderState(context: Context) {
    private val directory = File(context.noBackupFilesDir, "knowledge-reader")
    private val preferences = AtomicFile(File(directory, "type-size.json"))

    suspend fun read(source: KnowledgeReaderSource): KnowledgeReaderRecord = withContext(Dispatchers.IO) {
        lock.withLock { readRecord(source) }
    }

    suspend fun change(
        source: KnowledgeReaderSource,
        isCurrent: suspend () -> Boolean,
        update: (KnowledgeReaderRecord) -> KnowledgeReaderRecord,
    ): KnowledgeReaderRecord? = withContext(Dispatchers.IO) {
        lock.withLock {
            if (!isCurrent()) return@withLock null
            val current = readRecord(source)
            val changed = update(current)
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != source.generation) return@withLock null
            if (changed != current) file(source).save(AppJson.encodeToString(changed))
            changed
        }
    }

    suspend fun readTypeSize(): KnowledgeReaderTypeSize = withContext(Dispatchers.IO) {
        lock.withLock {
            preferences.readText()?.let { AppJson.decodeFromString<KnowledgeReaderTypeSize>(it) }
                ?: KnowledgeReaderTypeSize.STANDARD
        }
    }

    suspend fun setTypeSize(size: KnowledgeReaderTypeSize) = withContext(Dispatchers.IO) {
        lock.withLock { preferences.save(AppJson.encodeToString(size)) }
    }

    private fun readRecord(source: KnowledgeReaderSource): KnowledgeReaderRecord =
        file(source).readText()?.let { AppJson.decodeFromString<KnowledgeReaderRecord>(it) }
            ?.takeIf { it.version == source.version }
            ?: KnowledgeReaderRecord(source.version)

    private fun file(source: KnowledgeReaderSource) = AtomicFile(File(directory, "${source.storageKey}.json"))

    private fun AtomicFile.readText(): String? = try {
        openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }
    } catch (missing: java.io.FileNotFoundException) {
        if (baseFile.exists()) throw missing
        // A reader with no local state opens at the start of the document.
        null
    }

    private fun AtomicFile.save(text: String) {
        val stream = startWrite()
        try {
            stream.write(text.toByteArray(Charsets.UTF_8))
            finishWrite(stream)
        } catch (failure: Exception) {
            failWrite(stream)
            throw failure
        }
    }

    private companion object {
        val lock = Mutex()
    }
}
