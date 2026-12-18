package io.zer0.muse.knowledge.ingest

import io.zer0.muse.knowledge.retrieval.withAssistantLookup
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.net.toUri
import androidx.room.withTransaction
import io.zer0.common.AppJson
import io.zer0.common.Logger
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
import io.zer0.muse.rag.RagConfig
import io.zer0.muse.rag.RagService
import io.zer0.muse.ui.knowledge.ArchiveFormat
import io.zer0.muse.ui.knowledge.KnowledgeParsedArtifact
import io.zer0.muse.ui.knowledge.KnowledgeArchivePolicy
import io.zer0.muse.ui.knowledge.looksBinary
import io.zer0.muse.ui.knowledge.parseCoverageOf
import io.zer0.muse.ui.knowledge.readArchiveFiles
import io.zer0.muse.ui.knowledge.withParseCoverage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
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
    val assistantLookup: Boolean = true,
)

@Serializable
internal enum class KnowledgeImportResult { AVAILABLE, PARTIAL, NEEDS_OCR, FAILED }

internal data class KnowledgeImportTask(
    val id: String,
    val title: String,
    val state: KnowledgeJobState,
    val result: KnowledgeImportResult?,
    val details: KnowledgeArchiveImportDetails? = null,
    val libraryId: String = "",
    val folder: String = "",
    val documentId: String? = null,
    val isReplacement: Boolean = false,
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
                val isArchive = ArchiveFormat.fromFileName(request.title.lowercase(Locale.ROOT)) != null
                KnowledgeImportTask(
                    job.jobId, request.title, state, item?.let { finishedResult(state, it.resultReason) }, details,
                    libraryId = if (isArchive) item?.let { "kb-import-" + it.docId }.orEmpty() else request.libraryId,
                    folder = request.folder,
                    documentId = item?.docId?.takeUnless { isArchive },
                    isReplacement = request.expectedUpdatedAt != null,
                )
            }
        }) { it.toList() }
    }

    suspend fun enqueue(
        uri: Uri, libraryId: String, folder: String, replace: KnowledgeDocEntity? = null, assistantLookup: Boolean = true,
    ) =
        withContext(Dispatchers.IO) {
            check(KnowledgeWriteGate.isWriteAllowed() && !ProcessWriteGate.restoring)
            val title = displayName(uri)
            require(replace == null || ArchiveFormat.fromFileName(title.lowercase(Locale.ROOT)) == null)
            val staged = if (uri.scheme == "content" && !hasDurableReadGrant(uri)) stageAcquiredSource(uri, title) else null
            val request = KnowledgeImportRequest(
                staged?.let { Uri.fromFile(it).toString() } ?: uri.toString(),
                title, libraryId, folder, replace?.updatedAt, originalUri = uri.toString(), assistantLookup = assistantLookup,
            )
            // Once the ledger commits, recovery owns the file even if scheduling fails.
            withContext(NonCancellable) {
                val result = try {
                    val epoch = v2.getLatestEpoch()?.epochNo ?: 0
                    KnowledgeJobEnqueueService(database).enqueueReindex(
                        OWNER_TYPE,
                        AppJson.encodeToString(KnowledgeImportRequest.serializer(), request),
                        listOf(replace?.id ?: "doc-${UUID.randomUUID()}"),
                        epoch,
                    )
                } catch (error: Exception) {
                    staged?.let(::discard)
                    throw error
                }
                KnowledgeJobWorker.enqueue(context, result.jobId)
            }
        }

    internal suspend fun enqueueWorkspaceFile(
        uri: Uri,
        fileName: String,
        libraryId: String,
        versionKey: String,
        expectedSha256: String,
        canImport: suspend () -> Boolean,
    ): String = withContext(Dispatchers.IO) {
        val generation = ProcessWriteGate.generation
        check(KnowledgeWriteGate.isWriteAllowed() && !ProcessWriteGate.restoring)
        require(supportsWorkspaceFile(fileName))
        val jobId = "job-workspace-$versionKey"
        val existing = jobs.getJob(jobId)
        if (existing != null) {
            if (!KnowledgeJobState.valueOf(existing.state).isTerminal) KnowledgeJobWorker.enqueue(context, jobId)
            return@withContext jobId
        }
        check(libraries.getById(libraryId) != null && canImport())
        val staged = stageAcquiredSource(uri, fileName)
        var committed = false
        try {
            check(io.zer0.common.Hashing.sha256Hex(staged) == expectedSha256 && canImport())
            val request = KnowledgeImportRequest(
                uri = Uri.fromFile(staged).toString(),
                title = fileName,
                libraryId = libraryId,
                folder = "",
                originalUri = "workspace-snapshot:$versionKey",
            )
            withContext(NonCancellable) {
                check(KnowledgeWriteGate.isWriteAllowed() && !ProcessWriteGate.restoring &&
                    ProcessWriteGate.generation == generation && libraries.getById(libraryId) != null)
                val epoch = v2.getLatestEpoch()?.epochNo ?: 0
                KnowledgeJobEnqueueService(
                    jobDao = jobs,
                    newJobId = { jobId },
                    transactionRunner = io.zer0.muse.data.knowledge.KnowledgeTransactionRunner.room(database),
                ).enqueueReindex(
                    OWNER_TYPE,
                    AppJson.encodeToString(KnowledgeImportRequest.serializer(), request),
                    listOf("doc-workspace-$versionKey"),
                    epoch,
                )
                committed = true
                KnowledgeJobWorker.enqueue(context, jobId)
            }
            jobId
        } finally {
            if (!committed) discard(staged)
        }
    }

    internal fun supportsWorkspaceFile(fileName: String): Boolean =
        ArchiveFormat.fromFileName(fileName.lowercase(Locale.ROOT)) == null

    suspend fun recover() {
        io.zer0.common.resultOf { cleanupSources(System.currentTimeMillis()) }
            .onError { _, error -> Logger.w("KnowledgeImport", "Staging cleanup deferred until next startup", error) }
        jobs.getPendingJobs(OWNER_TYPE, listOf(KnowledgeJobState.QUEUED.name, KnowledgeJobState.RUNNING.name))
            .forEach { KnowledgeJobWorker.enqueue(context, it.jobId) }
    }

    internal suspend fun cleanupSources(now: Long) = withContext(Dispatchers.IO) {
        val active = mutableSetOf<File>()
        database.withTransaction {
            val ledger = jobs.getPendingJobs(OWNER_TYPE, KnowledgeJobState.entries.map { it.name })
            for (job in ledger) {
                val request = io.zer0.common.resultOf { decode(job.ownerId) }
                    .onError { _, _ -> Logger.w("KnowledgeImport", "Cannot decode the staging record") }
                    .getOrNull() ?: continue
                val staged = stagedFile(request) ?: continue
                val state = KnowledgeJobState.valueOf(job.state)
                if (state == KnowledgeJobState.SUCCEEDED || (state.isTerminal && now - job.updatedAt >= RETRY_TTL)) {
                    discard(staged)
                } else active += staged
            }
            val referenced = v2.referencedBlobs().toSet()
            sourceDirectory(context).listFiles()?.filter {
                it.name !in referenced && now - it.lastModified() >= RETRY_TTL
            }?.forEach(::discard)
        }
        acquiredSources.listFiles()?.filter {
            it.name.startsWith("source-") && it !in active && now - it.lastModified() >= RETRY_TTL
        }?.forEach(::discard)
        Unit
    }

    suspend fun cancel(jobId: String) {
        check(jobs.getJob(jobId)?.ownerType == OWNER_TYPE)
        val runner = JobRunner(jobs)
        jobs.getJobItems(jobId).forEach { runner.requestCancel(it.jobItemId) }
        KnowledgeJobWorker.enqueue(context, jobId)
    }

    suspend fun retry(jobId: String): Boolean {
        val accepted = database.withTransaction {
            if (!KnowledgeWriteGate.isWriteAllowed() || ProcessWriteGate.restoring) return@withTransaction false
            val job = jobs.getJob(jobId)?.takeIf { it.ownerType == OWNER_TYPE } ?: return@withTransaction false
            val request = decode(job.ownerId)
            if (stagedFile(request)?.isFile == false) return@withTransaction false
            val uri = request.uri.toUri()
            if (uri.scheme == "content" && !hasDurableReadGrant(uri)) return@withTransaction false
            if (request.libraryId.isNotBlank() &&
                ArchiveFormat.fromFileName(request.title.lowercase(Locale.ROOT)) == null &&
                libraries.getById(request.libraryId) == null
            ) return@withTransaction false
            val now = System.currentTimeMillis()
            if (jobs.retryImport(jobId, now) == 0) return@withTransaction false
            jobs.updateJobState(jobId, KnowledgeJobState.QUEUED.name, now)
            true
        }
        if (accepted) KnowledgeJobWorker.enqueue(context, jobId, append = true)
        return accepted
    }

    suspend fun process(item: KnowledgeJobItemEntity, ownerId: String, execution: JobRunner.JobExecution): JobStepResult =
        withContext(Dispatchers.IO) {
            val request = decode(ownerId)
            val archive = ArchiveFormat.fromFileName(request.title.lowercase(Locale.ROOT))
            val checkpoint = jobs.getJobItem(item.jobItemId)?.checkpoint.orEmpty()
            val outcome = when (checkpoint) {
                RELINK_AVAILABLE, PUBLISHED_AVAILABLE -> KnowledgeImportResult.AVAILABLE
                RELINK_PARTIAL, PUBLISHED_PARTIAL -> KnowledgeImportResult.PARTIAL
                else -> {
                    execution.advance(KnowledgeJobStage.PARSE, checkpoint)
                    if (archive == null) {
                        importDocument(
                            item, request, execution, request.uri.toUri(), request.originalUri ?: request.uri,
                            retryRelink = checkpoint == RETRY_PARTIAL,
                        )
                    } else {
                        importArchive(item, request, execution, archive)
                    }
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
        fun progress(): String = AppJson.encodeToString(
            KnowledgeArchiveImportDetails.serializer(),
            KnowledgeArchiveImportDetails(complete, partial, needsOcr, failed, problems),
        )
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
                    archiveCheckpoint = ::progress,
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
            execution.advance(KnowledgeJobStage.PUBLISH, progress())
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
        archiveCheckpoint: (() -> String)? = null,
        retryRelink: Boolean = false,
    ): KnowledgeImportResult {
        val existing = docs.getById(item.docId)
        val baseRevision = "rev-${item.jobItemId}-${item.docId}"
        val priorRevision = v2.getDoc(item.docId)?.currentRevisionId
        val publishedHere = existing != null &&
            (priorRevision == baseRevision || priorRevision?.startsWith("$baseRevision-retry-") == true)
        val retryPartial = existing != null && (publishedHere || retryRelink) && !existing.isInternal &&
            existing.fileType != io.zer0.muse.rag.SessionAttachment.FILE_TYPE &&
            publishedOutcome(existing) == KnowledgeImportResult.PARTIAL && existing.filePath == sourcePath &&
            existing.kbId == request.libraryId && KnowledgeFolderBrowser.folderPath(existing) == request.folder
        if (publishedHere && !retryPartial) {
            val prior = publishedOutcome(checkNotNull(existing))
            return if (prior == KnowledgeImportResult.PARTIAL) KnowledgeImportResult.FAILED else prior
        }
        val expectedUpdate = if (retryPartial) existing?.updatedAt else request.expectedUpdatedAt
        if (existing?.updatedAt != expectedUpdate) return KnowledgeImportResult.FAILED
        val requestRevision = if (retryPartial) "$baseRevision-retry-${UUID.randomUUID()}" else baseRevision
        val config = settings.getRagConfig()
        val parsed = parse(parseUri, request.title, config)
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
        val previous = archiveCheckpoint?.invoke() ?: if (retryRelink) RETRY_PARTIAL else ""
        execution.advance(KnowledgeJobStage.CHUNK, previous)
        val chunker = RagService.createReindexChunker(config)
        val chunks = mutableListOf<LocatedChunk>()
        if (plainText) {
            RagService.forEachStreamedChunkBatch(flowOf(content), config, chunker, RagService.STREAM_WINDOW_CHARS) { batch ->
                chunks += batch.map { LocatedChunk(it.content, "chunk:${it.index + 1}", PLAIN_TEXT) }
            }
        } else {
            // Keep each page independent so the next page cannot inherit its locator.
            parsed.blocks.forEach { block ->
                chunks += chunker.split(block.text).flatMap { chunk ->
                    RagService.splitOversizedPlainChunk(chunk, config.chunkSize, config.chunkOverlap)
                }.map { LocatedChunk(it.content, "", block.kind) }
                    .map { it.copy(locator = KnowledgeParsedArtifact.locator(block)) }
            }
        }
        check(chunks.isNotEmpty() && coversSourceText(content, chunks)) { "Incomplete index content" }
        val hash = RagService.computeContentHash(content)
        check(hash.isNotBlank())
        val artifact = if (plainText) null else KnowledgeParsedArtifact.of(item.docId, requestRevision, parsed.coverage, parsed.blocks)
        val fileType = request.title.substringAfterLast('.', "txt").lowercase(Locale.ROOT)
        if (execution.isCancelRequested()) return KnowledgeImportResult.FAILED
        coroutineContext.ensureActive()
        execution.advance(KnowledgeJobStage.PUBLISH, previous)
        val needsCopy = archiveLibraryName != null || request.uri != sourcePath
        val blob = if (needsCopy && content.length > INLINE_REVISION_CHARS) retainSource(content, hash) else ""
        val partial = parsed.coverage == ParseCoverage.PARTIAL
        suspend fun recordCommit(relinked: Boolean) {
            val checkpoint = if (archiveCheckpoint != null) {
                val details = AppJson.decodeFromString(KnowledgeArchiveImportDetails.serializer(), previous)
                AppJson.encodeToString(
                    KnowledgeArchiveImportDetails.serializer(),
                    if (partial) details.copy(partial = details.partial + 1) else details.copy(available = details.available + 1),
                )
            } else if (relinked) {
                if (partial) RELINK_PARTIAL else RELINK_AVAILABLE
            } else if (partial) PUBLISHED_PARTIAL else PUBLISHED_AVAILABLE
            execution.advance(KnowledgeJobStage.PUBLISH, checkpoint)
        }
        database.withTransaction {
            check(KnowledgeWriteGate.isWriteAllowed() && !ProcessWriteGate.restoring)
            check((v2.getLatestEpoch()?.epochNo ?: 0) == item.datasetEpoch)
            execution.requireLease(item.generationFence)
            if (execution.isCancelRequested()) return@withTransaction
            val current = docs.getById(item.docId)
            check(current?.updatedAt == expectedUpdate && v2.getDoc(item.docId)?.currentRevisionId == priorRevision) {
                "Document changed while importing"
            }
            if (current != null) check(docs.getLibraryDocument(current.id) == current)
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
            val initialMetadata = current?.metadataJson ?: if (request.assistantLookup) "{}" else withAssistantLookup("{}", false)
            val metadata = withParseCoverage(initialMetadata, parsed.coverage, parsed.coverageNote)
            if (current?.contentHash == hash && current.fileType == fileType && !retryPartial &&
                (blob.isEmpty() || mirror?.let { v2.getRevision(it.currentRevisionId)?.blobRef } == blob) &&
                (parseCoverageOf(current.metadataJson) ?: ParseCoverage.COMPLETE) == parsed.coverage &&
                (artifact == null || KnowledgeParsedArtifact.read(current.metadataJson)?.let { previous ->
                    KnowledgeParsedArtifact.matchesDocument(previous, current) && previous.blocks == artifact.blocks
                } == true)
            ) {
                docs.upsert(current.copy(filePath = sourcePath, metadataJson = metadata, updatedAt = now))
                mirror?.let { v2.setCurrentRevisionSource(current.id, it.currentRevisionId, sourceJson, now) }
                // Record the relink in the same transaction so recovery can prove it committed without a new revision.
                recordCommit(relinked = true)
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
                    preview = preview, origin = "import", createdAt = now, blobRef = blob,
                ),
            )
            val generation = publisher.stageGeneration(item.docId, requestRevision, chunks)
            // Layout normalization changes whitespace. Verify the immutable revision and the ordered index separately.
            val saved = checkNotNull(v2.getRevision(requestRevision))
            check(saved.docId == item.docId && saved.contentHash == hash && saved.preview == preview)
            if (content.length <= INLINE_REVISION_CHARS) check(saved.fullContent == content)
            if (blob.isNotEmpty()) check(saved.blobRef == hash)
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
            recordCommit(relinked = false)
        }
        rag.invalidateVectorCache()
        rag.invalidateTitlesCache()
        return if (parsed.coverage == ParseCoverage.PARTIAL) KnowledgeImportResult.PARTIAL else KnowledgeImportResult.AVAILABLE
    }

    // Whitespace is normalized and overlap adds repeated text. Every source character must still occur in order.
    private fun coversSourceText(source: String, chunks: List<LocatedChunk>): Boolean {
        var offset = 0
        for (chunk in chunks) {
            for (char in chunk.text) {
                while (offset < source.length && source[offset].isWhitespace()) offset++
                if (offset == source.length) return true
                if (source[offset] == char) offset++
            }
        }
        while (offset < source.length && source[offset].isWhitespace()) offset++
        return offset == source.length
    }

    private fun publishedOutcome(document: KnowledgeDocEntity): KnowledgeImportResult =
        if (parseCoverageOf(document.metadataJson) == ParseCoverage.PARTIAL) {
            KnowledgeImportResult.PARTIAL
        } else KnowledgeImportResult.AVAILABLE

    private suspend fun parse(uri: Uri, title: String, config: RagConfig): ParseOutcome {
        val ext = title.substringAfterLast('.', "").lowercase(Locale.ROOT)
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
            discard(temp)
        }
    }

    private fun retainSource(content: String, hash: String): String {
        val directory = sourceDirectory(context)
        check(directory.isDirectory || directory.mkdirs() || directory.isDirectory)
        val target = File(directory, hash)
        val temp = File.createTempFile("import-", ".part", directory)
        try {
            temp.bufferedWriter(Charsets.UTF_8).use { it.write(content) }
            check(io.zer0.common.Hashing.sha256Hex(temp) == hash)
            if (!temp.renameTo(target)) check(target.isFile && io.zer0.common.Hashing.sha256Hex(target) == hash)
            return hash
        } finally {
            discard(temp)
        }
    }

    private fun discard(file: File) {
        if (file.isFile && !file.delete()) Logger.w("KnowledgeImport", "Could not release a private import file")
    }

    private fun stagedFile(request: KnowledgeImportRequest): File? {
        if (request.originalUri == null || request.uri == request.originalUri) return null
        return io.zer0.muse.data.managedFileFromUri(acquiredSources, request.uri)?.takeIf { it.name.startsWith("source-") }
    }

    fun finish(ownerId: String) {
        stagedFile(decode(ownerId))?.let(::discard)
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
        private const val RETRY_TTL = 7L * 24 * 60 * 60 * 1000
        private const val PUBLISHED_AVAILABLE = "published:available"
        private const val PUBLISHED_PARTIAL = "published:partial"
        private const val RETRY_PARTIAL = "retry:partial"
        fun sourceDirectory(context: Context) = File(context.filesDir, "knowledge-import-sources")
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
