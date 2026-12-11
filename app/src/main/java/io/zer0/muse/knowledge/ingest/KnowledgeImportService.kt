package io.zer0.muse.knowledge.ingest

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.net.toUri
import androidx.room.withTransaction
import io.zer0.common.AppJson
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.knowledge.KnowledgeBaseEntity
import io.zer0.muse.data.knowledge.KnowledgeChunkEntity
import io.zer0.muse.data.knowledge.KnowledgeChunkFtsRow
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.data.knowledge.KnowledgeJobItemEntity
import io.zer0.muse.data.knowledge.KnowledgeV2DocEntity
import io.zer0.muse.data.knowledge.KnowledgeV2RevisionEntity
import io.zer0.muse.data.knowledge.SourceRef
import io.zer0.muse.data.session.MessageFtsManager
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.doc.DocumentParser
import io.zer0.muse.doc.OcrManager
import io.zer0.muse.knowledge.domain.JobStepResult
import io.zer0.muse.knowledge.domain.KnowledgeAvailability
import io.zer0.muse.knowledge.domain.KnowledgeJobStage
import io.zer0.muse.knowledge.domain.KnowledgeJobState
import io.zer0.muse.knowledge.domain.PublishResult
import io.zer0.muse.knowledge.index.GenerationPublisher
import io.zer0.muse.knowledge.jobs.JobRunner
import io.zer0.muse.knowledge.jobs.KnowledgeJobEnqueueService
import io.zer0.muse.knowledge.jobs.KnowledgeJobWorker
import io.zer0.muse.knowledge.jobs.KnowledgeWriteGate
import io.zer0.muse.rag.KnowledgeFolderBrowser
import io.zer0.muse.rag.RagService
import io.zer0.muse.ui.knowledge.ArchiveFormat
import io.zer0.muse.ui.knowledge.KnowledgeParsedArtifact
import io.zer0.muse.ui.knowledge.KnowledgeArchivePolicy
import io.zer0.muse.ui.knowledge.looksBinary
import io.zer0.muse.ui.knowledge.parseCoverageOf
import io.zer0.muse.ui.knowledge.readArchiveFiles
import io.zer0.muse.ui.knowledge.withParseCoverage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.coroutineContext

@Serializable
internal data class KnowledgeImportRequest(
    val uri: String,
    val title: String,
    val libraryId: String,
    val folder: String,
    val expectedUpdatedAt: Long? = null,
    val originalUri: String? = null,
)

@Serializable
internal enum class KnowledgeImportResult { AVAILABLE, PARTIAL, NEEDS_OCR, FAILED }

internal data class KnowledgeImportTask(
    val id: String,
    val title: String,
    val state: KnowledgeJobState,
    val result: KnowledgeImportResult?,
    val details: KnowledgeArchiveImportDetails? = null,
)

@Serializable
internal data class KnowledgeArchiveImportDetails(
    val available: Int,
    val partial: Int,
    val needsOcr: Int,
    val failed: Int,
    val problems: List<KnowledgeArchiveImportProblem>,
)

@Serializable
internal data class KnowledgeArchiveImportProblem(val name: String, val result: KnowledgeImportResult)

/** A durable import entry point. Only published revisions have a visible document row. */
internal class KnowledgeImportService(
    private val context: Context,
    private val database: MuseDb,
    private val settings: SettingsRepository,
    parser: DocumentParser,
    private val ocr: OcrManager,
    private val rag: RagService,
) {
    private val jobs = database.knowledgeJobDao()
    private val docs = database.knowledgeDocDao()
    private val libraries = database.knowledgeBaseDao()
    private val v2 = database.knowledgeV2Dao()
    private val adapter = DocumentParserAdapter(parser)
    private val publisher = GenerationPublisher(database)
    private val chunker = StructuredChunker(chunkSize = 500, chunkOverlap = 60)
    private val acquiredSources = File(context.filesDir, "knowledge-import-staging")

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun observeTasks() = jobs.observeRecentJobs(OWNER_TYPE, limit = 25).flatMapLatest { recent ->
        if (recent.isEmpty()) flowOf(emptyList())
        else combine(recent.map { job ->
            jobs.observeJobItems(job.jobId).map { items ->
                val request = decode(job.ownerId)
                val item = items.singleOrNull()
                val jobState = KnowledgeJobState.valueOf(job.state)
                val itemState = KnowledgeJobState.valueOf(item?.state ?: job.state)
                val state = if (itemState.isTerminal && !jobState.isTerminal) jobState else itemState
                val details = item?.checkpoint?.takeIf { it.startsWith("{") }?.let { checkpoint ->
                    io.zer0.common.resultOf {
                        AppJson.decodeFromString(KnowledgeArchiveImportDetails.serializer(), checkpoint)
                    }.getOrNull()
                }
                KnowledgeImportTask(job.jobId, request.title, state, item?.let { finishedResult(state, it.resultReason) }, details)
            }
        }) { it.toList() }
    }

    suspend fun enqueue(uri: Uri, libraryId: String, folder: String, replace: KnowledgeDocEntity? = null) =
        withContext(Dispatchers.IO) {
            check(KnowledgeWriteGate.isWriteAllowed() && !ProcessWriteGate.restoring)
            val title = displayName(uri)
            require(replace == null || ArchiveFormat.fromFileName(title.lowercase(Locale.ROOT)) == null)
            val staged = if (uri.scheme == "content" && !hasDurableReadGrant(uri)) stageAcquiredSource(uri, title) else null
            val request = KnowledgeImportRequest(
                staged?.let { Uri.fromFile(it).toString() } ?: uri.toString(),
                title, libraryId, folder, replace?.updatedAt, originalUri = uri.toString(),
            )
            val epoch = v2.getLatestEpoch()?.epochNo ?: 0
            val result = KnowledgeJobEnqueueService(database).enqueueReindex(
                OWNER_TYPE,
                AppJson.encodeToString(KnowledgeImportRequest.serializer(), request),
                listOf(replace?.id ?: "doc-${UUID.randomUUID()}"),
                epoch,
            )
            KnowledgeJobWorker.enqueue(context, result.jobId)
        }

    suspend fun recover() {
        jobs.getPendingJobs(OWNER_TYPE, listOf(KnowledgeJobState.SUCCEEDED.name))
            .forEach { finish(it.ownerId) }
        jobs.getPendingJobs(OWNER_TYPE, listOf(KnowledgeJobState.QUEUED.name, KnowledgeJobState.RUNNING.name))
            .forEach { KnowledgeJobWorker.enqueue(context, it.jobId) }
    }

    suspend fun cancel(jobId: String) {
        check(jobs.getJob(jobId)?.ownerType == OWNER_TYPE)
        val runner = JobRunner(jobs)
        jobs.getJobItems(jobId).forEach { runner.requestCancel(it.jobItemId) }
        KnowledgeJobWorker.enqueue(context, jobId)
    }

    suspend fun retry(jobId: String) {
        val accepted = database.withTransaction {
            if (jobs.getJob(jobId)?.ownerType != OWNER_TYPE) return@withTransaction false
            val now = System.currentTimeMillis()
            if (jobs.retryImport(jobId, now) == 0) return@withTransaction false
            jobs.updateJobState(jobId, KnowledgeJobState.QUEUED.name, now)
            true
        }
        if (accepted) KnowledgeJobWorker.enqueue(context, jobId, append = true)
    }

    suspend fun process(item: KnowledgeJobItemEntity, ownerId: String, execution: JobRunner.JobExecution): JobStepResult =
        withContext(Dispatchers.IO) {
            val request = decode(ownerId)
            val archive = ArchiveFormat.fromFileName(request.title.lowercase(Locale.ROOT))
            val completedRelink = if (request.expectedUpdatedAt == null) null else {
                when (jobs.getJobItem(item.jobItemId)?.checkpoint) {
                    RELINK_AVAILABLE -> KnowledgeImportResult.AVAILABLE
                    RELINK_PARTIAL -> KnowledgeImportResult.PARTIAL
                    else -> null
                }
            }
            val outcome = completedRelink ?: run {
                execution.advance(KnowledgeJobStage.PARSE)
                if (archive == null) {
                    importDocument(item, request, execution, request.uri.toUri(), request.originalUri ?: request.uri)
                } else {
                    importArchive(item, request, execution, archive)
                }
            }
            if (execution.isCancelRequested()) return@withContext JobStepResult.Cancelled(item.jobItemId)
            when (outcome) {
                KnowledgeImportResult.AVAILABLE -> JobStepResult.Succeeded(item.jobItemId, KnowledgeAvailability.KEYWORD_READY)
                KnowledgeImportResult.PARTIAL -> JobStepResult.Succeeded(
                    item.jobItemId, KnowledgeAvailability.PARTIAL_READY, listOf(outcome.name),
                )
                KnowledgeImportResult.NEEDS_OCR, KnowledgeImportResult.FAILED -> JobStepResult.Failed(
                    item.jobItemId, execution.currentStage, outcome.name, retryable = false,
                )
            }
        }

    private suspend fun importArchive(
        item: KnowledgeJobItemEntity,
        request: KnowledgeImportRequest,
        execution: JobRunner.JobExecution,
        format: ArchiveFormat,
    ): KnowledgeImportResult {
        val libraryId = "kb-import-${item.docId}"
        var complete = 0
        var partial = 0
        var needsOcr = 0
        var failed = 0
        val problems = mutableListOf<KnowledgeArchiveImportProblem>()
        readArchiveFiles(request.uri.toUri(), format, context, { !execution.isCancelRequested() }) { index, path, file ->
            if (execution.isCancelRequested()) return@readArchiveFiles
            val docId = "${item.docId}-${index}"
            val outcome = if (file == null) KnowledgeImportResult.FAILED else {
                val child = request.copy(
                    title = path.substringAfterLast('/'),
                    libraryId = libraryId,
                    folder = KnowledgeFolderBrowser.normalize(path.substringBeforeLast('/', "")),
                )
                importDocument(
                    item.copy(docId = docId), child, execution, Uri.fromFile(file),
                    "${format.sourceScheme}://${request.title}/${path}",
                    archiveLibraryName = request.title.substringBeforeLast('.').take(60).ifBlank { request.title.take(60) },
                )
            }
            when (outcome) {
                KnowledgeImportResult.AVAILABLE -> complete++
                KnowledgeImportResult.PARTIAL -> partial++
                KnowledgeImportResult.NEEDS_OCR -> needsOcr++
                KnowledgeImportResult.FAILED -> failed++
            }
            if (outcome != KnowledgeImportResult.AVAILABLE && path.isNotBlank() && problems.size < 25) {
                problems += KnowledgeArchiveImportProblem(path.takeLast(160), outcome)
            }
            execution.advance(
                KnowledgeJobStage.PUBLISH,
                AppJson.encodeToString(
                    KnowledgeArchiveImportDetails.serializer(),
                    KnowledgeArchiveImportDetails(complete, partial, needsOcr, failed, problems),
                ),
            )
        }
        return when {
            partial > 0 || (complete > 0 && failed + needsOcr > 0) -> KnowledgeImportResult.PARTIAL
            complete > 0 -> KnowledgeImportResult.AVAILABLE
            needsOcr > 0 && failed == 0 -> KnowledgeImportResult.NEEDS_OCR
            else -> KnowledgeImportResult.FAILED
        }
    }

    private suspend fun importDocument(
        item: KnowledgeJobItemEntity,
        request: KnowledgeImportRequest,
        execution: JobRunner.JobExecution,
        parseUri: Uri,
        sourcePath: String,
        archiveLibraryName: String? = null,
    ): KnowledgeImportResult {
        val existing = docs.getById(item.docId)
        val requestRevision = "rev-${item.jobItemId}-${item.docId}"
        if (existing != null && v2.getDoc(item.docId)?.currentRevisionId == requestRevision) {
            return publishedOutcome(existing)
        }
        if (existing?.updatedAt != request.expectedUpdatedAt) return KnowledgeImportResult.FAILED
        val parsed = parse(parseUri, request.title)
        if (parsed.coverage == ParseCoverage.NO_TEXT) {
            return if (parsed.ocrRequirement == OcrRequirement.REQUIRED_PENDING_POLICY) {
                KnowledgeImportResult.NEEDS_OCR
            } else KnowledgeImportResult.FAILED
        }
        if (parsed.coverage == ParseCoverage.FAILED || parsed.blocks.isEmpty()) return KnowledgeImportResult.FAILED
        val plainText = parsed.blocks.all { it.kind == PLAIN_TEXT }
        val content = if (plainText) parsed.blocks.joinToString("") { it.text }
            else KnowledgeParsedArtifact.joinedText(parsed.blocks)
        if (content.isBlank()) return KnowledgeImportResult.FAILED
        execution.advance(KnowledgeJobStage.CHUNK)
        // Chunk each source block independently so a match on one PDF page never inherits another page.
        val chunks = parsed.blocks.flatMap { block ->
            chunker.chunkFromBlocks(listOf(block)).map { it.copy(locator = KnowledgeParsedArtifact.locator(block)) }
        }
        val hash = RagService.computeContentHash(content)
        val artifact = if (plainText) null else KnowledgeParsedArtifact.of(item.docId, requestRevision, parsed.coverage, parsed.blocks)
        val fileType = request.title.substringAfterLast('.', "txt").lowercase(Locale.ROOT)
        if (execution.isCancelRequested()) return KnowledgeImportResult.FAILED
        coroutineContext.ensureActive()
        execution.advance(KnowledgeJobStage.PUBLISH)
        database.withTransaction {
            check(KnowledgeWriteGate.isWriteAllowed() && !ProcessWriteGate.restoring)
            check((v2.getLatestEpoch()?.epochNo ?: 0) == item.datasetEpoch)
            if (execution.isCancelRequested()) return@withTransaction
            val current = docs.getById(item.docId)
            check(current?.updatedAt == request.expectedUpdatedAt) { "Document changed while importing" }
            if (libraries.getById(request.libraryId) == null && archiveLibraryName != null) {
                libraries.upsert(KnowledgeBaseEntity(id = request.libraryId, name = archiveLibraryName))
            }
            check(libraries.getById(request.libraryId) != null) { "Destination library is unavailable" }
            if (archiveLibraryName == null && request.folder.isNotBlank()) {
                check(
                    database.knowledgeFolderDao().hasPathOrDescendant(request.libraryId, request.folder) ||
                        docs.getLibraryPlacements(request.libraryId).any {
                            KnowledgeFolderBrowser.isWithin(
                                KnowledgeFolderBrowser.folderPath(it.filePath, it.metadataJson), request.folder,
                            )
                        },
                ) { "Destination folder is unavailable" }
            }
            val now = System.currentTimeMillis()
            val preview = content.take(PREVIEW_CHARS).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
            val source = SourceRef(sourcePath.substringBefore(':'), sourcePath)
            val sourceJson = AppJson.encodeToString(SourceRef.serializer(), source)
            val mirror = v2.getDoc(item.docId)
            val metadata = withParseCoverage(current?.metadataJson ?: "{}", parsed.coverage, parsed.coverageNote)
            if (current?.contentHash == hash && current.fileType == fileType &&
                (parseCoverageOf(current.metadataJson) ?: ParseCoverage.COMPLETE) == parsed.coverage &&
                (artifact == null || KnowledgeParsedArtifact.read(current.metadataJson)?.let { previous ->
                    KnowledgeParsedArtifact.matchesDocument(previous, current) && previous.blocks == artifact.blocks
                } == true)
            ) {
                docs.upsert(current.copy(filePath = sourcePath, metadataJson = metadata, updatedAt = now))
                mirror?.let { v2.setCurrentRevisionSource(current.id, it.currentRevisionId, sourceJson, now) }
                // Record the relink in the same transaction so recovery can prove it committed without a new revision.
                val checkpoint = if (parsed.coverage == ParseCoverage.PARTIAL) RELINK_PARTIAL else RELINK_AVAILABLE
                execution.advance(KnowledgeJobStage.PUBLISH, checkpoint)
                return@withTransaction
            }
            if (mirror == null) {
                v2.insertDoc(
                    KnowledgeV2DocEntity(
                        docId = item.docId, ownerType = "UserLibrary", ownerId = request.libraryId,
                        datasetEpoch = item.datasetEpoch, sourceRefJson = sourceJson, createdAt = now, updatedAt = now,
                    ),
                )
            }
            val revisionNo = v2.getMaxRevisionNo(item.docId) + 1
            v2.insertRevision(
                KnowledgeV2RevisionEntity(
                    revisionId = requestRevision, docId = item.docId, revisionNo = revisionNo, contentHash = hash,
                    fullContent = content.takeIf { it.length <= INLINE_REVISION_CHARS }.orEmpty(),
                    preview = preview, origin = "import", createdAt = now,
                ),
            )
            val generation = publisher.stageGeneration(item.docId, requestRevision, chunks)
            val reconstructed = parsed.blocks.joinToString(if (plainText) "" else "\n") { block ->
                chunker.reconstruct(chunker.chunkFromBlocks(listOf(block)).map { it.text })
            }.let { if (plainText) it else it.trim() }
            check(RagService.computeContentHash(reconstructed) == hash) { "Index text did not match the revision" }
            check(publisher.validate(generation, requestRevision, hash) { stored ->
                if (stored == chunks.map { it.text }) hash else ""
            } == null) { "Index verification failed" }
            check(publisher.publish(generation, requestRevision) is PublishResult.Published) { "Index publication failed" }
            v2.setCurrentRevisionSource(item.docId, requestRevision, sourceJson, now)

            val doc = KnowledgeFolderBrowser.withFolderPath(
                KnowledgeDocEntity(
                    id = item.docId, title = current?.title ?: request.title, content = preview, filePath = sourcePath,
                    fileType = fileType,
                    createdAt = current?.createdAt ?: now, updatedAt = now, chunkCount = chunks.size, kbId = request.libraryId,
                    contentHash = hash,
                    metadataJson = if (artifact == null) KnowledgeParsedArtifact.markStale(metadata) else KnowledgeParsedArtifact.attach(metadata, artifact),
                ),
                request.folder,
            )
            val chunksDao = database.knowledgeChunkDao()
            val fts = database.knowledgeChunkFtsDao()
            chunksDao.deleteByDoc(item.docId)
            fts.deleteByDocRaw(item.docId)
            chunks.mapIndexed { index, chunk ->
                KnowledgeChunkEntity(
                    id = "chunk-${requestRevision}-${index}", docId = doc.id, content = chunk.text, chunkIndex = index,
                    metadataJson = AppJson.encodeToString(JsonObject.serializer(), JsonObject(mapOf("locator" to JsonPrimitive(chunk.locator)))),
                )
            }.chunked(128).forEach { rows ->
                chunksDao.insertAll(rows)
                fts.insertAll(rows.map { KnowledgeChunkFtsRow(it.id, it.docId, MessageFtsManager.toNgram(it.content)) })
            }
            docs.upsert(doc)
        }
        rag.invalidateVectorCache()
        rag.invalidateTitlesCache()
        return if (parsed.coverage == ParseCoverage.PARTIAL) KnowledgeImportResult.PARTIAL else KnowledgeImportResult.AVAILABLE
    }

    private fun publishedOutcome(document: KnowledgeDocEntity): KnowledgeImportResult =
        if (parseCoverageOf(document.metadataJson) == ParseCoverage.PARTIAL) {
            KnowledgeImportResult.PARTIAL
        } else KnowledgeImportResult.AVAILABLE

    private suspend fun parse(uri: Uri, title: String): ParseOutcome {
        val ext = title.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val config = settings.getRagConfig()
        val bytes = sourceLength(uri)
        if (bytes > MAX_FILE_BYTES || ext == "doc") return ParseOutcome(ParseCoverage.FAILED, emptyList())
        return when {
            ext in PARSED_TYPES -> adapter.parseToOutcome(
                uri, context, title, config.documentParserType, config.cloudParserEndpoint,
                config.mineruEndpoint, config.mineruToken,
            )
            ext in IMAGE_TYPES -> {
                val extracted = ocr.recognize(uri, context)
                if (extracted.isBlank()) ParseOutcome(ParseCoverage.NO_TEXT, emptyList(), OcrRequirement.REQUIRED_PENDING_POLICY)
                else ParseOutcome(ParseCoverage.COMPLETE, listOf(ParsedBlock(extracted, section = 1)))
            }
            looksBinary(uri, context) -> ParseOutcome(ParseCoverage.FAILED, emptyList())
            else -> {
                val blocks = mutableListOf<ParsedBlock>()
                var count = 0
                val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Source is unavailable")
                input.bufferedReader(Charsets.UTF_8).use { reader ->
                    reader.collectKnowledgeText { piece ->
                        coroutineContext.ensureActive()
                        count += piece.length
                        if (count > MAX_FILE_BYTES) throw IOException("Knowledge source exceeds the import limit")
                        blocks += ParsedBlock(piece, section = blocks.size + 1, kind = PLAIN_TEXT)
                    }
                }
                if (blocks.isEmpty()) ParseOutcome(ParseCoverage.NO_TEXT, emptyList())
                else ParseOutcome(ParseCoverage.COMPLETE, blocks)
            }
        }
    }

    private fun hasDurableReadGrant(uri: Uri): Boolean =
        context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }

    private suspend fun stageAcquiredSource(uri: Uri, title: String): File {
        check(acquiredSources.isDirectory || acquiredSources.mkdirs())
        val format = ArchiveFormat.fromFileName(title.lowercase(Locale.ROOT))
        val limit = if (format == null) MAX_FILE_BYTES else KnowledgeArchivePolicy.MAX_ARCHIVE_BYTES
        val temp = File.createTempFile("source-", ".part", acquiredSources)
        val extension = title.substringAfterLast('.', "txt").filter(Char::isLetterOrDigit).take(12).ifBlank { "txt" }
        val complete = File(acquiredSources, temp.nameWithoutExtension + "." + extension)
        try {
            val source = context.contentResolver.openInputStream(uri) ?: throw IOException("Source is unavailable")
            source.use { input ->
                temp.outputStream().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var copied = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        copied += count
                        if (copied > limit) throw IOException("Knowledge source exceeds the import limit")
                        output.write(buffer, 0, count)
                    }
                }
            }
            check(temp.renameTo(complete)) { "Could not stage the source" }
            return complete
        } finally {
            if (temp.isFile) temp.delete()
        }
    }

    fun finish(ownerId: String) {
        val request = decode(ownerId)
        if (request.uri == request.originalUri) return
        val uri = request.uri.toUri()
        val staged = uri.path?.takeIf { uri.scheme == "file" }?.let(::File) ?: return
        if (staged.parentFile == acquiredSources && staged.name.startsWith("source-")) staged.delete()
    }

    private fun sourceLength(uri: Uri): Long {
        if (uri.scheme == "file") return uri.path?.let { File(it).length() } ?: -1
        return context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else -1
        } ?: -1
    }

    private fun displayName(uri: Uri): String =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "document"

    private fun decode(ownerId: String): KnowledgeImportRequest =
        AppJson.decodeFromString(KnowledgeImportRequest.serializer(), ownerId)

    private fun finishedResult(state: KnowledgeJobState, reason: String): KnowledgeImportResult? = when (state) {
        KnowledgeJobState.SUCCEEDED -> KnowledgeImportResult.AVAILABLE
        KnowledgeJobState.SUCCEEDED_WITH_WARNINGS -> KnowledgeImportResult.PARTIAL
        KnowledgeJobState.FAILED -> if (reason == KnowledgeImportResult.NEEDS_OCR.name) {
            KnowledgeImportResult.NEEDS_OCR
        } else KnowledgeImportResult.FAILED
        KnowledgeJobState.QUEUED, KnowledgeJobState.RUNNING, KnowledgeJobState.WAITING_FOR_INPUT,
        KnowledgeJobState.CANCEL_REQUESTED, KnowledgeJobState.CANCELLED -> null
    }

    companion object {
        const val OWNER_TYPE = "KnowledgeImport"
        private const val MAX_FILE_BYTES = 50L * 1024 * 1024
        private const val PREVIEW_CHARS = 200_000
        private const val INLINE_REVISION_CHARS = 200_000
        private const val PLAIN_TEXT = "text"
        private const val RELINK_AVAILABLE = "relink:available"
        private const val RELINK_PARTIAL = "relink:partial"
        private val PARSED_TYPES = setOf("pdf", "docx", "epub", "pptx", "xlsx")
        private val IMAGE_TYPES = setOf("png", "jpg", "jpeg", "bmp", "webp", "gif")
    }
}
