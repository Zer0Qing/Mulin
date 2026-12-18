package io.zer0.muse.data.media

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.image.ImageGenParams
import io.zer0.ai.image.ImageModelCatalog
import io.zer0.ai.image.ImageService
import io.zer0.ai.video.VideoGenRequest
import io.zer0.ai.video.VideoGenerationService
import io.zer0.ai.video.VideoTaskReference
import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal class MediaReferenceUnavailableException(message: String) : IllegalStateException(message)

/** Parameters captured for an image task submitted from Media Studio or Chat. */
@Serializable
data class StudioImageRequest(
    val prompt: String,
    val providerId: String,
    val modelId: String,
    val size: String = "1024x1024",
    val quality: String = "standard",
    val style: String = "",
    val n: Int = 1,
    val referenceImageUri: String? = null,
    val responseFormat: String = "url",
    val workflowRequestHash: String? = null,
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val requiresOriginalReference: Boolean = false,
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val receivedImageCount: Int? = null,
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val imageRequestInterrupted: Boolean = false,
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val requireAvailableModel: Boolean = false,
)

/** Parameters captured for a video task submitted from Media Studio or Chat. */
@Serializable
data class StudioVideoRequest(
    val prompt: String,
    val providerId: String,
    val modelId: String,
    val duration: Int = 5,
    val resolution: String = "720p",
    val aspectRatio: String = "16:9",
    val referenceImageUri: String? = null,
    val remoteTask: VideoTaskReference? = null,
    val resultUrl: String? = null,
    val submissionPending: Boolean? = null,
    val requiresOriginalReferences: Boolean = false,
    val workflowRequestHash: String? = null,
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val requireAvailableModel: Boolean = false,
)

internal data class WorkflowMediaOwner(val sessionId: String, val taskId: String) {
    fun mediaTaskId(kind: String): String =
        UUID.nameUUIDFromBytes("workflow-media\u0000$sessionId\u0000$taskId\u0000$kind".encodeToByteArray()).toString()
}

internal enum class MediaTaskRecovery {
    RETRY,
    QUERY_VIDEO,
    DOWNLOAD_VIDEO,
    DOWNLOAD_VIDEO_WITH_REFRESH,
    DOWNLOAD_IMAGES,
    IMAGE_LINK_UNAVAILABLE,
    SUBMISSION_UNCERTAIN,
    REFERENCES_REQUIRED,
}

internal data class ToolVideoResult(
    val taskId: String,
    val localUri: String?,
    val resultUrl: String?,
    val status: String?,
    val recovery: MediaTaskRecovery?,
    val error: String?,
)

internal fun mediaTaskRecovery(task: MediaGenTaskEntity): MediaTaskRecovery = mediaTaskRecovery(task, canDownloadImages = false)

internal fun mediaTaskRecovery(task: MediaGenTaskEntity, canDownloadImages: Boolean): MediaTaskRecovery {
    val hasReference = task.referenceImagePath?.let(::File)?.let { it.isFile && it.canRead() && it.length() > 0 } == true
    if (task.kind != MediaGenTaskEntity.KIND_VIDEO) {
        val request = resultOf { AppJson.decodeFromString(StudioImageRequest.serializer(), task.paramsJson) }.getOrNull()
        if (task.source == MediaGenTaskEntity.SOURCE_STUDIO) {
            if (request?.receivedImageCount != null) {
                return if (canDownloadImages) MediaTaskRecovery.DOWNLOAD_IMAGES else MediaTaskRecovery.IMAGE_LINK_UNAVAILABLE
            }
            if (request?.imageRequestInterrupted == true) return MediaTaskRecovery.SUBMISSION_UNCERTAIN
        }
        return if ((task.referenceImagePath != null || request?.requiresOriginalReference == true) && !hasReference) {
            MediaTaskRecovery.REFERENCES_REQUIRED
        } else {
            MediaTaskRecovery.RETRY
        }
    }
    val request = readVideoTaskRequest(task.paramsJson) ?: return MediaTaskRecovery.SUBMISSION_UNCERTAIN
    return when {
        request.resultUrl != null && request.remoteTask != null -> MediaTaskRecovery.DOWNLOAD_VIDEO_WITH_REFRESH
        request.resultUrl != null -> MediaTaskRecovery.DOWNLOAD_VIDEO
        request.remoteTask != null -> MediaTaskRecovery.QUERY_VIDEO
        request.submissionPending == false && (request.requiresOriginalReferences || task.referenceImagePath != null) &&
            !hasReference -> MediaTaskRecovery.REFERENCES_REQUIRED
        request.submissionPending == false -> MediaTaskRecovery.RETRY
        else -> MediaTaskRecovery.SUBMISSION_UNCERTAIN
    }
}

private fun readVideoTaskRequest(paramsJson: String): StudioVideoRequest? =
    runCatching { AppJson.decodeFromString(StudioVideoRequest.serializer(), paramsJson) }
        .onFailure { Logger.w("MediaGenerationManager", "无法读取视频任务参数: ${it.javaClass.simpleName}") }
        .getOrNull()

internal fun isVideoSubmissionUncertain(task: MediaGenTaskEntity): Boolean =
    mediaTaskRecovery(task) == MediaTaskRecovery.SUBMISSION_UNCERTAIN

internal fun mediaRemoteVideoId(task: MediaGenTaskEntity): String? = task.takeIf { it.kind == MediaGenTaskEntity.KIND_VIDEO }
    ?.let { readVideoTaskRequest(it.paramsJson)?.remoteTask?.taskId?.takeIf(String::isNotBlank) }

private fun remoteVideoUrl(source: String): String? = source.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }

internal fun canResumeWorkflowMedia(task: MediaGenTaskEntity): Boolean =
    task.kind == MediaGenTaskEntity.KIND_VIDEO && task.status in setOf(MediaGenTaskEntity.STATUS_FAILED, MediaGenTaskEntity.STATUS_CANCELLED) &&
        mediaTaskRecovery(task) in setOf(MediaTaskRecovery.QUERY_VIDEO, MediaTaskRecovery.DOWNLOAD_VIDEO, MediaTaskRecovery.DOWNLOAD_VIDEO_WITH_REFRESH)

private fun canContinueWorkflowMedia(task: MediaGenTaskEntity): Boolean = canResumeWorkflowMedia(task) ||
    (
        task.kind == MediaGenTaskEntity.KIND_VIDEO && task.status == MediaGenTaskEntity.STATUS_FAILED &&
            mediaTaskRecovery(task) in setOf(MediaTaskRecovery.RETRY, MediaTaskRecovery.REFERENCES_REQUIRED)
        )

private fun workflowRequestHash(task: MediaGenTaskEntity): String? = when (task.kind) {
    MediaGenTaskEntity.KIND_IMAGE -> runCatching {
        AppJson.decodeFromString(StudioImageRequest.serializer(), task.paramsJson).workflowRequestHash
    }.onFailure { Logger.w("MediaGenerationManager", "Invalid workflow image state: ${it.javaClass.simpleName}") }.getOrNull()
    MediaGenTaskEntity.KIND_VIDEO -> readVideoTaskRequest(task.paramsJson)?.workflowRequestHash
    else -> null
}

private fun isWorkflowProviderMedia(source: String): Boolean = remoteVideoUrl(source) != null ||
    source.startsWith("data:image/", ignoreCase = true) || source.startsWith("data:video/", ignoreCase = true)

enum class MediaAssetDeleteResult {
    DELETED,
    ALREADY_REMOVED,
    FAILED,
    CLEANUP_PENDING,
}

/**
 * Process-surviving coordinator for image and video generation tasks.
 *
 * Persists task lifecycle and downloaded local assets in Room so users can leave the screen,
 * cancel/retry tasks, browse the Gallery, and unify outputs from Studio, Chat Draw Mode, and LLM tools.
 */
class MediaGenerationManager(
    private val context: Context,
    private val dao: MediaGenDao,
    private val storage: MediaAssetStorage,
    private val settings: SettingsRepository,
    private val imageService: ImageService,
    private val videoGenerationService: VideoGenerationService,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val lifecycleMutex = Mutex()
    private val assetDeleteMutex = Mutex()
    // 只有真正向服务商提交生成（图片 generate / 视频 generateVideo）才占许可；
    // 查询远端任务（resumeVideo）、下载与重新下载结果不经过这里。
    private val generationLimiter = MediaGenerationLimiter()

    private data class ImageDownloads(
        val sources: List<String>,
        val expiresAt: Long,
        val saved: Int,
        val writeGeneration: Long,
    ) {
        fun isCurrent() = !ProcessWriteGate.restoring && ProcessWriteGate.generation == writeGeneration
    }

    private val pendingImageDownloads = linkedMapOf<String, ImageDownloads>()
    private val imageDownloadExpiry = mutableMapOf<String, Job>()
    private val mutableImageDownloadTasks = MutableStateFlow<Set<String>>(emptySet())
    internal val imageDownloadTasks = mutableImageDownloadTasks.asStateFlow()

    @Synchronized
    private fun imageDownloads(taskId: String): ImageDownloads? {
        val pending = pendingImageDownloads[taskId] ?: return null
        if (pending.isCurrent() && pending.expiresAt > SystemClock.elapsedRealtime()) return pending
        discardImageDownloads(taskId)
        return null
    }

    @Synchronized
    private fun discardImageDownloads(taskId: String) {
        imageDownloadExpiry.remove(taskId)?.cancel()
        if (pendingImageDownloads.remove(taskId) != null) mutableImageDownloadTasks.value = pendingImageDownloads.keys.toSet()
    }

    @Synchronized
    private fun retainImageDownloads(taskId: String, batch: ImageDownloads, sources: List<String>, saved: Int) {
        if (sources.isEmpty() || !batch.isCurrent() || batch.expiresAt <= SystemClock.elapsedRealtime()) {
            discardImageDownloads(taskId)
            return
        }
        val previous = pendingImageDownloads.put(taskId, batch.copy(sources = sources, saved = saved))
        if (pendingImageDownloads.size > MAX_IMAGE_RETRY_TASKS) {
            discardImageDownloads(pendingImageDownloads.keys.first())
        }
        mutableImageDownloadTasks.value = pendingImageDownloads.keys.toSet()
        if (previous == null) {
            imageDownloadExpiry[taskId] = scope.launch {
                delay((batch.expiresAt - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                imageDownloads(taskId)
            }
        }
    }
    private val assetDeletions by lazy {
        MediaAssetDeletionStore(
            File(context.filesDir, MediaAssetStorage.ROOT_FOLDER),
            File(context.noBackupFilesDir, "media-asset-deletions"),
        )
    }

    private val publications by lazy {
        MediaAssetPublication(
            File(context.filesDir, MediaAssetStorage.ROOT_FOLDER),
            File(context.noBackupFilesDir, "media-asset-publications"),
        )
    }

    private val startupRecovery = scope.async {
        dao.markRunningTasksInterrupted(
            errorMessage = context.getString(R.string.media_studio_task_interrupted),
            updatedAt = System.currentTimeMillis(),
        )
        if (!ProcessWriteGate.restoring) settlePublications(publications.pending())
        resultOf { recoverAssetDeletions() }
            .onError { _, error -> Logger.w(TAG, "无法恢复作品删除", error) }
    }

    fun observeTasks(): Flow<List<MediaGenTaskEntity>> = dao.observeAllTasks()

    internal fun observeHiddenTasks(): Flow<List<MediaGenTaskEntity>> = dao.observeHiddenTasks()

    fun observeActiveTasks(): Flow<List<MediaGenTaskEntity>> = dao.observeActiveTasks()

    fun observeAssets(): Flow<List<MediaGenAssetEntity>> = dao.observeAllAssets().onStart { startupRecovery.await() }

    internal fun observeGallery(kind: String, favorites: Boolean, limit: Int) =
        dao.observeGallery(kind, favorites, limit).onStart { startupRecovery.await() }

    internal fun observeRecoverableTasks(kind: String, limit: Int) =
        dao.observeRecoverableTasks(kind, limit).onStart { startupRecovery.await() }

    internal fun observeStudioHistory(kind: String, limit: Int) =
        dao.observeStudioHistory(kind, limit).onStart { startupRecovery.await() }

    internal suspend fun reuseReference(taskId: String, required: Boolean): String? = withContext(Dispatchers.IO) {
        val path = dao.getTaskById(taskId)?.referenceImagePath
        if (path == null && !required) return@withContext null
        if (path == null || !storage.hasReusableReference(path)) {
            throw MediaReferenceUnavailableException(context.getString(R.string.media_studio_reference_unavailable))
        }
        Uri.fromFile(File(path)).toString()
    }

    fun observeAssetsPage(query: String, limit: Int): Flow<List<MediaGenAssetEntity>> =
        dao.observeAssetPage(query, limit).onStart { startupRecovery.await() }

    fun observeAsset(id: String): Flow<MediaGenAssetEntity?> = dao.observeAsset(id).onStart { startupRecovery.await() }

    fun observeTaskWithAssets(id: String): Flow<MediaTaskWithAssets?> = dao.observeTaskWithAssets(id).onStart { startupRecovery.await() }

    internal fun observeTasksByNumber(query: String): Flow<List<MediaGenTaskEntity>> {
        val number = query.trim()
        if (number.isEmpty()) return flowOf(emptyList())
        val encodedNumber = AppJson.encodeToString(String.serializer(), number)
        return dao.observeTaskNumberCandidates(number, encodedNumber)
            .map { candidates ->
                val local = candidates.firstOrNull { it.id == number }
                if (local != null) listOf(local) else candidates.filter { mediaRemoteVideoId(it) == number }
            }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .onStart { startupRecovery.await() }
    }

    /** Enqueue and run a background image generation task; returns immediately with the new task ID. */
    suspend fun submitImageTask(request: StudioImageRequest, source: String = MediaGenTaskEntity.SOURCE_STUDIO): String {
        startupRecovery.await()
        val writeGeneration = ProcessWriteGate.generation
        check(!ProcessWriteGate.restoring)
        val taskId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        if (request.requiresOriginalReference && request.referenceImageUri.isNullOrBlank()) {
            throw MediaReferenceUnavailableException(context.getString(R.string.media_studio_reference_unavailable))
        }
        val sanitizedRequest = request.copy(
            referenceImageUri = null,
            requiresOriginalReference = !request.referenceImageUri.isNullOrBlank(),
        )
        val cachedRefPath = cacheTaskReference(request.referenceImageUri, taskId)
        val task = MediaGenTaskEntity(
            id = taskId,
            kind = MediaGenTaskEntity.KIND_IMAGE,
            status = MediaGenTaskEntity.STATUS_RUNNING,
            prompt = request.prompt,
            providerId = request.providerId,
            modelId = request.modelId,
            paramsJson = AppJson.encodeToString(StudioImageRequest.serializer(), sanitizedRequest),
            referenceImagePath = cachedRefPath,
            elapsedSeconds = 0,
            errorMessage = null,
            source = source,
            createdAt = now,
            updatedAt = now,
        )
        startStudioTask(task, writeGeneration) {
            runImageJob(taskId, request, cachedRefPath, retainStudioDownloads = source == MediaGenTaskEntity.SOURCE_STUDIO)
        }
        return taskId
    }

    /** Enqueue and run a background video generation task; returns immediately with the new task ID. */
    suspend fun submitVideoTask(request: StudioVideoRequest, source: String = MediaGenTaskEntity.SOURCE_STUDIO): String {
        startupRecovery.await()
        val writeGeneration = ProcessWriteGate.generation
        check(!ProcessWriteGate.restoring)
        val taskId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        if (request.requiresOriginalReferences && request.referenceImageUri.isNullOrBlank()) {
            throw MediaReferenceUnavailableException(context.getString(R.string.media_studio_reference_unavailable))
        }
        val cachedRefPath = cacheTaskReference(request.referenceImageUri, taskId)
        val sanitizedRequest = request.copy(
            referenceImageUri = null,
            submissionPending = false,
            requiresOriginalReferences = request.requiresOriginalReferences || request.referenceImageUri != null,
        )
        val task = MediaGenTaskEntity(
            id = taskId,
            kind = MediaGenTaskEntity.KIND_VIDEO,
            status = MediaGenTaskEntity.STATUS_RUNNING,
            prompt = request.prompt,
            providerId = request.providerId,
            modelId = request.modelId,
            paramsJson = AppJson.encodeToString(StudioVideoRequest.serializer(), sanitizedRequest),
            referenceImagePath = cachedRefPath,
            elapsedSeconds = 0,
            errorMessage = null,
            source = source,
            createdAt = now,
            updatedAt = now,
        )
        startStudioTask(task, writeGeneration) {
            runVideoJob(taskId, sanitizedRequest.copy(referenceImageUri = request.referenceImageUri), cachedRefPath)
        }
        return taskId
    }

    private suspend fun startStudioTask(task: MediaGenTaskEntity, writeGeneration: Long, runTask: suspend () -> Unit) {
        lifecycleMutex.withLock {
            withContext(NonCancellable) {
                check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == writeGeneration)
                val job = scope.launch(start = CoroutineStart.LAZY) { runTask() }
                // The task needs a registered stop target as soon as Room shows the new row.
                trackActiveJob(task.id, job)
                try {
                    dao.upsertTask(task)
                    if (!job.start()) {
                        dao.finishRunningTask(task.id, MediaGenTaskEntity.STATUS_CANCELLED, null, System.currentTimeMillis())
                    }
                } catch (error: Exception) {
                    job.cancel()
                    throw error
                }
            }
        }
    }

    private suspend fun cacheTaskReference(source: String?, taskId: String): String? = source?.takeIf(String::isNotBlank)?.let {
        storage.persistReferenceImage(it, taskId)
            ?: throw MediaReferenceUnavailableException(context.getString(R.string.media_studio_reference_unavailable))
    }

    private fun trackActiveJob(taskId: String, job: Job) {
        activeJobs[taskId] = job
        job.invokeOnCompletion { activeJobs.remove(taskId, job) }
    }

    private fun referenceForProvider(source: String?, cachedPath: String?): String? {
        if (cachedPath == null || source?.startsWith("data:", ignoreCase = true) == true ||
            source?.startsWith("https://", ignoreCase = true) == true ||
            source?.startsWith("http://", ignoreCase = true) == true
        ) {
            return source
        }
        if (!storage.hasReusableReference(cachedPath)) {
            throw MediaReferenceUnavailableException(context.getString(R.string.media_studio_reference_unavailable))
        }
        return storage.readFileAsDataUri(cachedPath)
            ?: throw MediaReferenceUnavailableException(context.getString(R.string.media_studio_reference_unavailable))
    }

    /**
     * Record and locally cache images generated externally (e.g. Chat Draw Mode or LLM `generate_image`).
     * Returns `file://` URIs for persisted files, falling back to original sources on storage failure.
     */
    suspend fun recordExternalImageResult(
        prompt: String,
        providerId: String,
        modelId: String,
        rawSources: List<String>,
        paramsJson: String = "{}",
        source: String = MediaGenTaskEntity.SOURCE_CHAT,
        params: ImageGenParams? = null,
    ): List<String> {
        if (rawSources.isEmpty()) return emptyList()
        startupRecovery.await()
        val taskId = UUID.randomUUID().toString()
        val reference = params?.referenceImageUri?.trim()?.takeIf { it.isNotEmpty() }
        // 不为复用额外访问远端地址，也不把工具传入的字符串解释成本机路径。
        val inline = when {
            reference == null -> ""
            reference.startsWith("data:image/", true) -> reference
            reference.all { it.isLetterOrDigit() || it in "+/=\r\n" } -> "data:image/jpeg;base64,$reference"
            else -> ""
        }
        val referencePath = inline.takeIf { it.isNotEmpty() }?.let { storage.persistReferenceImage(it, taskId) }
        val storedParams = params?.let {
            AppJson.encodeToString(
                StudioImageRequest.serializer(),
                StudioImageRequest(
                    prompt = prompt, providerId = providerId, modelId = modelId, size = it.size, quality = it.quality,
                    style = it.style, n = it.n, responseFormat = it.responseFormat, requiresOriginalReference = reference != null,
                ),
            )
        } ?: paramsJson
        val now = System.currentTimeMillis()
        val attempts = mutableListOf<String>()
        val committedAssets = mutableSetOf<String>()
        val assets = mutableListOf<MediaGenAssetEntity>()
        try {
            dao.upsertTask(
                MediaGenTaskEntity(
                    id = taskId,
                    kind = MediaGenTaskEntity.KIND_IMAGE,
                    status = MediaGenTaskEntity.STATUS_RUNNING,
                    prompt = prompt,
                    providerId = providerId,
                    modelId = modelId,
                    paramsJson = storedParams,
                    referenceImagePath = referencePath,
                    source = source,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            val resolvedUris = rawSources.map { raw ->
                val assetId = beginPublication(attempts)
                val stored = storage.persistImage(raw, assetId) ?: return@map raw
                assets += MediaGenAssetEntity(
                    id = assetId,
                    taskId = taskId,
                    kind = MediaGenTaskEntity.KIND_IMAGE,
                    localPath = stored.localPath,
                    remoteUrl = stored.remoteUrl,
                    mimeType = stored.mimeType,
                    width = stored.width,
                    height = stored.height,
                    prompt = prompt,
                    modelId = modelId,
                    providerId = providerId,
                    paramsJson = storedParams,
                    createdAt = now,
                )
                "file://${stored.localPath}"
            }
            val finishedAt = System.currentTimeMillis()
            val committed = publishAssets(taskId, assets, finishedAt, committedAssets, rawSources.size)
            return if (committed) resolvedUris else rawSources
        } catch (e: CancellationException) {
            finishExternalImageFailure(taskId, MediaGenTaskEntity.STATUS_CANCELLED, null)
            throw e
        } catch (e: Exception) {
            finishExternalImageFailure(taskId, MediaGenTaskEntity.STATUS_FAILED, e.message)
            throw e
        } finally {
            settlePublications(attempts, committedAssets)
        }
    }

    private suspend fun finishExternalImageFailure(taskId: String, status: String, message: String?) {
        withContext(NonCancellable) {
            resultOf { dao.finishRunningTask(taskId, status, message, System.currentTimeMillis()) }
                .onError { _, error -> Logger.w(TAG, "外部生图任务状态等待恢复", error) }
        }
    }

    /**
     * Record and locally cache a video generated externally (e.g. LLM `generate_video`).
     * Returns `file://` URI for the downloaded local file, falling back to [rawSource] on failure.
     */
    suspend fun recordExternalVideoResult(
        prompt: String,
        providerId: String,
        modelId: String,
        rawSource: String,
        paramsJson: String = "{}",
        source: String = MediaGenTaskEntity.SOURCE_TOOL,
    ): String {
        val request = StudioVideoRequest(
            prompt = prompt,
            providerId = providerId,
            modelId = modelId,
            resultUrl = rawSource,
            submissionPending = false,
        )
        return runInlineVideoJob(request, source, assetParamsJson = paramsJson).localUri ?: rawSource
    }

    internal suspend fun generateToolVideo(provider: ProviderConfig, request: VideoGenRequest): ToolVideoResult {
        val task = StudioVideoRequest(
            prompt = request.prompt,
            providerId = provider.id,
            modelId = request.model,
            duration = request.duration,
            resolution = request.resolution,
            aspectRatio = request.aspectRatio,
            submissionPending = false,
            requiresOriginalReferences = request.referenceImages.isNotEmpty(),
        )
        return runInlineVideoJob(task, MediaGenTaskEntity.SOURCE_TOOL, provider, request)
    }

    internal suspend fun generateWorkflowImage(
        owner: WorkflowMediaOwner,
        request: StudioImageRequest,
        canExecute: suspend () -> Boolean,
    ): MediaTaskWithAssets? {
        val serializer = StudioImageRequest.serializer()
        val hash = Hashing.sha256Hex(AppJson.encodeToString(serializer, request.copy(workflowRequestHash = null)))
        val persisted = request.copy(referenceImageUri = null, workflowRequestHash = hash)
        val task = workflowMediaTask(
            owner,
            MediaGenTaskEntity.KIND_IMAGE,
            request.prompt,
            request.providerId,
            request.modelId,
            AppJson.encodeToString(serializer, persisted),
        )
        return runWorkflowMedia(task, hash, canExecute) {
            runImageJob(task.id, request, cachedRefPath = null, workflowPermit = canExecute)
        }
    }

    internal suspend fun generateWorkflowVideo(
        owner: WorkflowMediaOwner,
        provider: ProviderConfig,
        request: VideoGenRequest,
        canExecute: suspend () -> Boolean,
    ): MediaTaskWithAssets? {
        val parameters = listOf(
            provider.id, request.model, request.prompt, request.duration.toString(), request.resolution, request.aspectRatio,
            request.width.toString(), request.height.toString(), request.frameRate.toString(), request.numFrames.toString(),
            request.negativePrompt, request.baseUrl.orEmpty(), request.videoGenerationsPath.orEmpty(),
        ) + request.referenceImages
        val hash = Hashing.sha256Hex(AppJson.encodeToString(ListSerializer(String.serializer()), parameters))
        val persisted = StudioVideoRequest(
            prompt = request.prompt, providerId = provider.id, modelId = request.model, duration = request.duration,
            resolution = request.resolution, aspectRatio = request.aspectRatio, submissionPending = false,
            requiresOriginalReferences = request.referenceImages.isNotEmpty(), workflowRequestHash = hash,
        )
        val task = workflowMediaTask(
            owner,
            MediaGenTaskEntity.KIND_VIDEO,
            request.prompt,
            provider.id,
            request.model,
            AppJson.encodeToString(StudioVideoRequest.serializer(), persisted),
        )
        return runWorkflowMedia(task, hash, canExecute) { existing ->
            val video = existing?.let { requireNotNull(readVideoTaskRequest(it.paramsJson)) } ?: persisted
            runVideoJob(
                task.id,
                video,
                cachedRefPath = null,
                selectedProvider = provider,
                submission = request,
                workflowPermit = canExecute,
            )
        }
    }

    private fun workflowMediaTask(
        owner: WorkflowMediaOwner,
        kind: String,
        prompt: String,
        providerId: String,
        modelId: String,
        paramsJson: String,
    ): MediaGenTaskEntity {
        val now = System.currentTimeMillis()
        return MediaGenTaskEntity(
            owner.mediaTaskId(kind), kind, MediaGenTaskEntity.STATUS_RUNNING, prompt, providerId, modelId, paramsJson,
            source = MediaGenTaskEntity.SOURCE_WORKFLOW, createdAt = now, updatedAt = now,
        )
    }

    private suspend fun runWorkflowMedia(
        task: MediaGenTaskEntity,
        requestHash: String,
        canExecute: suspend () -> Boolean,
        generate: suspend (MediaGenTaskEntity?) -> Unit,
    ): MediaTaskWithAssets? = supervisorScope {
        startupRecovery.await()
        val job = lifecycleMutex.withLock {
            if (!canExecute()) return@supervisorScope null
            val existing = dao.getTaskById(task.id)
            if (existing != null && (existing.source != task.source || existing.kind != task.kind || workflowRequestHash(existing) != requestHash)) {
                return@supervisorScope null
            }
            activeJobs[task.id]?.let { return@withLock it }
            if (existing != null && !canContinueWorkflowMedia(existing)) return@withLock null
            val child = launch(start = CoroutineStart.LAZY) { generate(existing) }
            try {
                withContext(NonCancellable) {
                    if (existing == null) {
                        dao.upsertTask(task)
                    } else {
                        dao.updateTaskStatus(task.id, MediaGenTaskEntity.STATUS_RUNNING, null, System.currentTimeMillis())
                    }
                    trackActiveJob(task.id, child)
                    if (!child.start()) {
                        dao.finishRunningTask(task.id, MediaGenTaskEntity.STATUS_CANCELLED, null, System.currentTimeMillis())
                    }
                }
                child
            } catch (error: Exception) {
                child.cancel()
                throw error
            }
        }
        job?.join()
        val saved = dao.getTaskWithAssets(task.id) ?: return@supervisorScope null
        saved.takeIf { it.task.source == task.source && workflowRequestHash(it.task) == requestHash }
    }

    internal suspend fun readWorkflowAsset(asset: MediaGenAssetEntity, maxBytes: Int): ReviewedMediaBytes? =
        storage.readReviewedMedia(asset, maxBytes)

    private suspend fun runInlineVideoJob(
        request: StudioVideoRequest,
        source: String,
        provider: ProviderConfig? = null,
        submission: VideoGenRequest? = null,
        assetParamsJson: String? = null,
    ): ToolVideoResult = supervisorScope {
        startupRecovery.await()
        val taskId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val job = async(start = CoroutineStart.LAZY) {
            runVideoJob(
                taskId,
                request,
                cachedRefPath = null,
                assetParamsJson = assetParamsJson,
                selectedProvider = provider,
                submission = submission,
            )
        }
        val localUri = try {
            lifecycleMutex.withLock {
                currentCoroutineContext().ensureActive()
                withContext(NonCancellable) {
                    trackActiveJob(taskId, job)
                    val url = request.resultUrl?.let(::remoteVideoUrl)
                    val persisted = request.copy(
                        resultUrl = url,
                        submissionPending = if (request.resultUrl != null && url == null) null else request.submissionPending,
                    )
                    dao.upsertTask(
                        MediaGenTaskEntity(
                            id = taskId,
                            kind = MediaGenTaskEntity.KIND_VIDEO,
                            status = MediaGenTaskEntity.STATUS_RUNNING,
                            prompt = request.prompt,
                            providerId = request.providerId,
                            modelId = request.modelId,
                            paramsJson = AppJson.encodeToString(StudioVideoRequest.serializer(), persisted),
                            source = source,
                            createdAt = now,
                            updatedAt = now,
                        ),
                    )
                    if (!job.start()) {
                        dao.finishRunningTask(taskId, MediaGenTaskEntity.STATUS_CANCELLED, null, System.currentTimeMillis())
                    }
                }
            }
            job.await()
        } catch (error: CancellationException) {
            currentCoroutineContext().ensureActive()
            null
        } finally {
            job.cancel()
            withContext(NonCancellable) { job.join() }
        }
        val task = dao.getTaskById(taskId)
        ToolVideoResult(
            taskId = taskId,
            localUri = localUri,
            resultUrl = task?.let { readVideoTaskRequest(it.paramsJson)?.resultUrl },
            status = task?.status,
            recovery = task?.let(::mediaTaskRecovery),
            error = task?.errorMessage,
        )
    }

    suspend fun cancelTask(taskId: String): Boolean {
        val job = activeJobs[taskId] ?: return false
        // Once requested, stopping still takes effect if the user leaves the screen while the task is busy.
        return withContext(NonCancellable) {
            val stopped = lifecycleMutex.withLock {
                if (activeJobs[taskId] !== job || ProcessWriteGate.restoring) return@withLock false
                val changed = dao.finishRunningTask(taskId, MediaGenTaskEntity.STATUS_CANCELLED, null, System.currentTimeMillis()) == 1
                if (changed) job.cancel()
                changed
            }
            // 已取得图片地址时，等待下载清理把尚未发布的地址交回。不能持有发布锁等待，也不阻塞视频回执。
            if (stopped && !job.isCompleted) {
                val task = dao.getTaskById(taskId)
                if (task?.kind == MediaGenTaskEntity.KIND_IMAGE && task.source == MediaGenTaskEntity.SOURCE_STUDIO &&
                    mediaTaskRecovery(task) == MediaTaskRecovery.IMAGE_LINK_UNAVAILABLE
                ) kotlinx.coroutines.withTimeoutOrNull(2_000L) { job.join() }
            }
            stopped
        }
    }

    suspend fun retryTask(taskId: String, refreshVideoLink: Boolean = false, expectedUpdatedAt: Long? = null): String? {
        startupRecovery.await()
        val version = expectedUpdatedAt ?: dao.getTaskById(taskId)?.updatedAt ?: return null
        return lifecycleMutex.withLock {
            if (ProcessWriteGate.restoring) return@withLock null
            val prev = dao.getTaskById(taskId) ?: return@withLock null
            if (prev.updatedAt != version || prev.hiddenFromRecent || activeJobs[taskId]?.isCompleted == false ||
                (prev.status != MediaGenTaskEntity.STATUS_FAILED && prev.status != MediaGenTaskEntity.STATUS_CANCELLED)
            ) {
                return@withLock null
            }

            val pending = imageDownloads(taskId)
            val recovery = mediaTaskRecovery(prev, canDownloadImages = pending != null)
            if (recovery == MediaTaskRecovery.SUBMISSION_UNCERTAIN || recovery == MediaTaskRecovery.REFERENCES_REQUIRED ||
                recovery == MediaTaskRecovery.IMAGE_LINK_UNAVAILABLE ||
                (prev.source == MediaGenTaskEntity.SOURCE_WORKFLOW && !canResumeWorkflowMedia(prev)) ||
                (refreshVideoLink && recovery != MediaTaskRecovery.DOWNLOAD_VIDEO_WITH_REFRESH)
            ) {
                return@withLock null
            }

            val job = when (prev.kind) {
                MediaGenTaskEntity.KIND_IMAGE -> {
                    val parsed = runCatching { AppJson.decodeFromString(StudioImageRequest.serializer(), prev.paramsJson) }
                        .onFailure { Logger.w(TAG, "重试使用任务保留的生图参数", it) }
                        .getOrDefault(StudioImageRequest(prev.prompt, prev.providerId, prev.modelId))
                    scope.launch(start = CoroutineStart.LAZY) {
                        if (recovery == MediaTaskRecovery.DOWNLOAD_IMAGES) {
                            runStudioImageDownloads(taskId, parsed, requireNotNull(pending))
                        } else {
                            runImageJob(
                                taskId,
                                parsed.copy(referenceImageUri = null),
                                prev.referenceImagePath,
                                retainStudioDownloads = prev.source == MediaGenTaskEntity.SOURCE_STUDIO,
                            )
                        }
                    }
                }
                MediaGenTaskEntity.KIND_VIDEO -> {
                    val parsed = readVideoTaskRequest(prev.paramsJson) ?: return@withLock null
                    val request = parsed.copy(referenceImageUri = null, resultUrl = if (refreshVideoLink) null else parsed.resultUrl)
                    scope.launch(start = CoroutineStart.LAZY) {
                        runVideoJob(taskId, request, prev.referenceImagePath)
                    }
                }
                else -> return@withLock null
            }
            withContext(NonCancellable) {
                val claimed = try {
                    dao.claimTaskRetry(taskId, version, System.currentTimeMillis(), resetElapsed = recovery == MediaTaskRecovery.RETRY)
                } catch (error: Exception) {
                    job.cancel()
                    throw error
                }
                if (claimed != 1) {
                    job.cancel()
                    return@withContext null
                }
                trackActiveJob(taskId, job)
                if (!job.start()) {
                    dao.finishRunningTask(taskId, MediaGenTaskEntity.STATUS_CANCELLED, null, System.currentTimeMillis())
                    return@withContext null
                }
                taskId
            }
        }
    }

    internal suspend fun setTaskHidden(taskId: String, expectedUpdatedAt: Long, hidden: Boolean): Boolean {
        startupRecovery.await()
        return lifecycleMutex.withLock {
            if (ProcessWriteGate.restoring) return@withLock false
            dao.setTaskHidden(taskId, expectedUpdatedAt, hidden, System.currentTimeMillis()) == 1
        }
    }

    suspend fun deleteTask(taskId: String) {
        lifecycleMutex.withLock {
            activeJobs.remove(taskId)?.cancel()
            discardImageDownloads(taskId)
            val task = dao.getTaskById(taskId)
            if (task?.source == MediaGenTaskEntity.SOURCE_WORKFLOW) {
                // Preserve the submission identity after the user dismisses the Studio entry.
                dao.updateTaskStatus(taskId, MediaGenTaskEntity.STATUS_DISMISSED, null, System.currentTimeMillis())
            } else {
                dao.deleteTask(taskId)
            }
        }
    }

    suspend fun toggleFavorite(assetId: String) {
        dao.toggleAssetFavorite(assetId)
    }

    suspend fun deleteAsset(assetId: String): MediaAssetDeleteResult = withContext(Dispatchers.IO) {
        startupRecovery.await()
        assetDeleteMutex.withLock {
            withContext(NonCancellable) { deleteAssetLocked(assetId) }
        }
    }

    private suspend fun deleteAssetLocked(assetId: String): MediaAssetDeleteResult {
        if (ProcessWriteGate.restoring) return MediaAssetDeleteResult.FAILED
        val generation = ProcessWriteGate.generation
        var prepared: MediaAssetDeletionStore.Deletion? = null
        try {
            recoverAssetDeletions()
            val asset = dao.getAssetById(assetId) ?: return MediaAssetDeleteResult.ALREADY_REMOVED
            check(!assetDeletions.isPending(assetId))
            val paths = listOfNotNull(asset.localPath, asset.thumbnailPath).distinct().filterNot {
                isMediaFileReferenced(assetId, it)
            }
            prepared = assetDeletions.prepare(assetId, paths)
            prepared?.let(assetDeletions::stage)
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
            check(dao.deleteAsset(assetId, asset.localPath, asset.thumbnailPath, asset.createdAt) == 1)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            Logger.w(TAG, "无法删除作品", error)
            if (prepared != null && !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation) {
                resultOf { recoverAssetDeletions() }
                    .onError { _, failure -> Logger.w(TAG, "无法恢复作品文件", failure) }
            }
            return MediaAssetDeleteResult.FAILED
        }
        if (prepared == null) return MediaAssetDeleteResult.DELETED
        val finalized = resultOf {
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
            assetDeletions.finish(prepared, restore = shouldRestoreDeletion(prepared))
        }.onError { _, error -> Logger.w(TAG, "作品记录已移除，暂存文件等待清理", error) }
        return if (finalized.isSuccess) MediaAssetDeleteResult.DELETED else MediaAssetDeleteResult.CLEANUP_PENDING
    }

    private suspend fun recoverAssetDeletions() {
        if (ProcessWriteGate.restoring) return
        val generation = ProcessWriteGate.generation
        assetDeletions.recover { deletion ->
            check(!ProcessWriteGate.restoring)
            val restore = shouldRestoreDeletion(deletion)
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
            restore
        }
    }

    private suspend fun shouldRestoreDeletion(deletion: MediaAssetDeletionStore.Deletion): Boolean =
        dao.getAssetById(deletion.record.assetId) != null || assetDeletions.originalPaths(deletion).any { path ->
            isMediaFileReferenced(deletion.record.assetId, path)
        }

    private suspend fun isMediaFileReferenced(assetId: String, path: String): Boolean {
        if (dao.isMediaFileReferencedElsewhere(assetId, path)) return true
        val original = File(path).canonicalFile
        return dao.findChatMediaReferences(original.name, Uri.encode(original.name)).any { row ->
            row.videoFileUri?.let { referencesMediaPath(it, original) } == true ||
                AppJson.decodeFromString(ListSerializer(String.serializer()), row.imageUrlsJson)
                    .any { referencesMediaPath(it, original) }
        }
    }

    private suspend fun beginPublication(attempts: MutableList<String>): String {
        val id = UUID.randomUUID().toString()
        attempts += id
        withContext(Dispatchers.IO) { publications.begin(id) }
        return id
    }

    private suspend fun publishAssets(
        taskId: String,
        assets: List<MediaGenAssetEntity>,
        updatedAt: Long,
        committedAssets: MutableSet<String>,
        received: Int = assets.size,
        previouslySaved: Int = 0,
        partialSaveMessage: Int = R.string.media_images_partial_save,
    ): Boolean {
        currentCoroutineContext().ensureActive()
        return withContext(NonCancellable) {
            val saved = previouslySaved + assets.size
            val saveError = if (received > saved) {
                context.getString(partialSaveMessage, received, saved)
            } else {
                null
            }
            dao.finishRunningTaskWithAssets(taskId, assets, updatedAt, saveError).also { committed ->
                if (committed) assets.mapTo(committedAssets) { it.id }
            }
        }
    }

    private suspend fun settlePublications(attempts: List<String>, committedAssets: Set<String> = emptySet()) {
        if (attempts.isEmpty()) return
        withContext(NonCancellable + Dispatchers.IO) {
            for (id in attempts) {
                if (ProcessWriteGate.restoring) break
                resultOf {
                    val generation = ProcessWriteGate.generation
                    val committed = id in committedAssets || dao.getAssetById(id) != null
                    if (!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation) {
                        publications.settle(id, published = committed)
                    }
                }
                    .onError { _, error -> Logger.w(TAG, "媒体暂存等待恢复", error) }
            }
        }
    }

    private suspend fun runStudioImageDownloads(taskId: String, request: StudioImageRequest, batch: ImageDownloads) {
        val received = requireNotNull(request.receivedImageCount)
        val attempts = mutableListOf<String>()
        val committedAssets = mutableSetOf<String>()
        val remaining = ArrayDeque(batch.sources)
        val missing = mutableListOf<String>()
        // 本轮已落盘但尚未发布的来源：取消后需连同未处理链接一起保留，否则这部分图会丢。
        val savedSources = mutableListOf<String>()
        val now = System.currentTimeMillis()
        val assets = mutableListOf<MediaGenAssetEntity>()
        val assetParams = AppJson.encodeToString(
            StudioImageRequest.serializer(),
            request.copy(receivedImageCount = null, imageRequestInterrupted = false),
        )
        // 生成已被受理（可能已计费）：取消或异常时保留尚未取回的链接，之后只重试下载，不再重新生成。
        suspend fun retainUnfinishedDownloads() {
            val sources = buildList {
                addAll(missing)
                addAll(remaining)
                addAll(savedSources)
            }.filter { it.length <= MAX_IMAGE_RETRY_URL_LENGTH }.take(MAX_IMAGE_RETRY_LINKS)
            if (sources.isEmpty()) return
            withContext(NonCancellable) { retainImageDownloads(taskId, batch, sources, batch.saved) }
        }
        try {
            while (remaining.isNotEmpty()) {
                currentCoroutineContext().ensureActive()
                if (!batch.isCurrent()) return
                if (batch.expiresAt <= SystemClock.elapsedRealtime()) break
                val source = remaining.first()
                val assetId = beginPublication(attempts)
                when (val result = storage.persistStudioImage(source, assetId)) {
                    StudioImageWrite.RetryDownload -> {
                        if (missing.size < MAX_IMAGE_RETRY_LINKS && source.length <= MAX_IMAGE_RETRY_URL_LENGTH) missing += source
                        remaining.removeFirst()
                    }
                    StudioImageWrite.Unavailable -> remaining.removeFirst()
                    is StudioImageWrite.Saved -> {
                        remaining.removeFirst()
                        savedSources += source
                        val stored = result.file
                        assets += MediaGenAssetEntity(
                            id = assetId, taskId = taskId, kind = MediaGenTaskEntity.KIND_IMAGE,
                            localPath = stored.localPath, remoteUrl = stored.remoteUrl, mimeType = stored.mimeType,
                            width = stored.width, height = stored.height, prompt = request.prompt,
                            modelId = request.modelId, providerId = request.providerId, paramsJson = assetParams, createdAt = now,
                        )
                    }
                }
            }
            lifecycleMutex.withLock {
                currentCoroutineContext().ensureActive()
                if (!batch.isCurrent()) return@withLock
                withContext(NonCancellable) {
                    val committed = publishAssets(
                        taskId,
                        assets,
                        now,
                        committedAssets,
                        received,
                        previouslySaved = batch.saved,
                        partialSaveMessage = R.string.media_studio_image_download_partial,
                    )
                    if (committed) retainImageDownloads(taskId, batch, missing, batch.saved + assets.size)
                }
            }
        } catch (cancelled: CancellationException) {
            if (batch.isCurrent()) {
                withContext(NonCancellable) {
                    dao.finishRunningTask(taskId, MediaGenTaskEntity.STATUS_CANCELLED, null, System.currentTimeMillis())
                    retainUnfinishedDownloads()
                }
            }
            throw cancelled
        } catch (error: Exception) {
            Logger.w(TAG, "Studio image download failed: " + error.javaClass.simpleName)
            if (batch.isCurrent()) {
                withContext(NonCancellable) {
                    dao.finishRunningTask(
                        taskId,
                        MediaGenTaskEntity.STATUS_FAILED,
                        context.getString(R.string.media_studio_image_download_partial, received, batch.saved),
                        System.currentTimeMillis(),
                    )
                    retainUnfinishedDownloads()
                }
            }
        } finally {
            settlePublications(attempts, committedAssets)
        }
    }

    private suspend fun runImageJob(
        taskId: String,
        request: StudioImageRequest,
        cachedRefPath: String?,
        workflowPermit: (suspend () -> Boolean)? = null,
        retainStudioDownloads: Boolean = false,
    ) {
        val attempts = mutableListOf<String>()
        val committedAssets = mutableSetOf<String>()
        val assets = mutableListOf<MediaGenAssetEntity>()
        var callProviderId = request.providerId
        var callModelId = request.modelId
        var imageCheckpoint: StudioImageRequest? = null
        val writeGeneration = ProcessWriteGate.generation
        try {
            val provider = if (request.providerId.isBlank()) settings.get() else settings.getProviderById(request.providerId)
            val route = when (
                val resolution = MediaGenerationRouting.resolveImage(
                    providers = listOfNotNull(provider),
                    activeProviderId = provider?.id,
                    providerId = request.providerId,
                    modelId = request.modelId,
                )
            ) {
                is MediaGenerationRoute.Ready -> resolution
                is MediaGenerationRoute.Unavailable -> error(context.getString(resolution.issue.messageRes))
            }
            val effectiveModel = route.modelId.ifBlank { imageService.defaultModelFor(route.provider).orEmpty() }
            if (request.requireAvailableModel) {
                val models = route.provider.models.filter { it.supportsImageOutput() }
                check(
                    models.any { it.id == effectiveModel } ||
                        (models.isEmpty() && imageService.defaultModelFor(route.provider) == effectiveModel),
                ) { context.getString(R.string.err_image_gen_model_no_output) }
            }
            if (cachedRefPath != null || !request.referenceImageUri.isNullOrBlank()) {
                check(ImageModelCatalog.resolveById(effectiveModel)?.supportsReferenceImage != false) {
                    context.getString(R.string.media_studio_reference_model_unsupported)
                }
            }
            val refInput = referenceForProvider(request.referenceImageUri, cachedRefPath)
            callProviderId = route.provider.id
            callModelId = effectiveModel
            val params = ImageGenParams(
                model = effectiveModel,
                size = request.size,
                quality = request.quality,
                style = request.style,
                responseFormat = request.responseFormat,
                n = request.n.coerceAtLeast(1),
                referenceImageUri = refInput,
            )
            if (workflowPermit?.invoke() == false) throw CancellationException("Workflow image access withdrawn")
            // 许可在写“已提交”检查点之前获取：排队期间被取消的任务不会留下受理痕迹，也不会提交。
            val urls = generationLimiter.withPermit(route.provider.id) {
                if (workflowPermit?.invoke() == false) throw CancellationException("Workflow image access withdrawn")
                if (retainStudioDownloads) {
                    val checkpoint = request.copy(
                        providerId = callProviderId,
                        modelId = callModelId,
                        referenceImageUri = null,
                        requiresOriginalReference = refInput != null || request.requiresOriginalReference,
                        imageRequestInterrupted = true,
                    )
                    if (!saveImageCheckpoint(taskId, checkpoint, writeGeneration)) return@withPermit null
                    imageCheckpoint = checkpoint
                }
                currentCoroutineContext().ensureActive()
                imageService.generate(request.prompt, params, route.provider)
            }
            if (urls == null) return
            if (urls.isEmpty()) error(context.getString(R.string.err_image_gen_no_result))
            val submitted = imageCheckpoint
            if (submitted != null) {
                val checkpoint = submitted.copy(receivedImageCount = urls.size, imageRequestInterrupted = false)
                imageCheckpoint = checkpoint
                if (!saveImageCheckpoint(taskId, checkpoint, writeGeneration)) return
                io.zer0.muse.data.routing.ModelCallHealthStore.recordSuccess(
                    providerId = callProviderId,
                    modelId = callModelId,
                    role = io.zer0.muse.data.routing.ModelCallRole.IMAGE,
                )
                runStudioImageDownloads(
                    taskId,
                    checkpoint,
                    ImageDownloads(
                        urls,
                        SystemClock.elapsedRealtime() + IMAGE_RETRY_WINDOW_MS,
                        0,
                        writeGeneration,
                    ),
                )
                return
            }

            val now = System.currentTimeMillis()
            for (raw in urls) {
                if (workflowPermit?.invoke() == false) throw CancellationException("Workflow image access withdrawn")
                if (workflowPermit != null && !isWorkflowProviderMedia(raw)) continue
                val assetId = beginPublication(attempts)
                val stored = storage.persistImage(raw, assetId) ?: continue
                assets += MediaGenAssetEntity(
                    id = assetId,
                    taskId = taskId,
                    kind = MediaGenTaskEntity.KIND_IMAGE,
                    localPath = stored.localPath,
                    remoteUrl = stored.remoteUrl,
                    mimeType = stored.mimeType,
                    width = stored.width,
                    height = stored.height,
                    prompt = request.prompt,
                    modelId = effectiveModel,
                    providerId = route.provider.id,
                    paramsJson = AppJson.encodeToString(
                        StudioImageRequest.serializer(),
                        request.copy(
                            providerId = route.provider.id, modelId = effectiveModel, referenceImageUri = null,
                            requiresOriginalReference = refInput != null || request.requiresOriginalReference,
                        ),
                    ),
                    createdAt = now,
                )
            }
            if (workflowPermit?.invoke() == false) throw CancellationException("Workflow image access withdrawn")
            val committed = publishAssets(taskId, assets, now, committedAssets, urls.size)
            if (committed && assets.isNotEmpty()) {
                io.zer0.muse.data.routing.ModelCallHealthStore.recordSuccess(
                    providerId = callProviderId,
                    modelId = callModelId,
                    role = io.zer0.muse.data.routing.ModelCallRole.IMAGE,
                )
            }
        } catch (e: CancellationException) {
            if (!retainStudioDownloads || !ProcessWriteGate.restoring && ProcessWriteGate.generation == writeGeneration) {
                withContext(NonCancellable) {
                    dao.finishRunningTask(taskId, MediaGenTaskEntity.STATUS_CANCELLED, null, System.currentTimeMillis())
                }
            }
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "runImageJob failed taskId=$taskId: ${e.message}")
            if (retainStudioDownloads && (ProcessWriteGate.restoring || ProcessWriteGate.generation != writeGeneration)) return
            imageCheckpoint?.takeIf { it.receivedImageCount == null && e !is java.io.IOException }?.let {
                saveImageCheckpoint(taskId, it.copy(imageRequestInterrupted = false), writeGeneration)
            }
            io.zer0.muse.data.routing.ModelCallHealthStore.recordFailure(
                providerId = callProviderId,
                modelId = callModelId,
                role = io.zer0.muse.data.routing.ModelCallRole.IMAGE,
                errorKind = e::class.simpleName,
                errorText = e.message,
            )
            dao.finishRunningTask(
                id = taskId,
                status = MediaGenTaskEntity.STATUS_FAILED,
                errorMessage = e.message ?: context.getString(R.string.err_chat_unknown),
                updatedAt = System.currentTimeMillis(),
            )
        } finally {
            settlePublications(attempts, committedAssets)
        }
    }

    private suspend fun saveImageCheckpoint(taskId: String, request: StudioImageRequest, writeGeneration: Long): Boolean =
        withContext(NonCancellable) {
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != writeGeneration) return@withContext false
            dao.updateRunningTaskParams(
                taskId, AppJson.encodeToString(StudioImageRequest.serializer(), request), System.currentTimeMillis(),
            ) == 1
        }

    private suspend fun runVideoJob(
        taskId: String,
        request: StudioVideoRequest,
        cachedRefPath: String?,
        assetParamsJson: String? = null,
        selectedProvider: ProviderConfig? = null,
        submission: VideoGenRequest? = null,
        workflowPermit: (suspend () -> Boolean)? = null,
    ): String? {
        val attempts = mutableListOf<String>()
        val committedAssets = mutableSetOf<String>()
        var persistedRequest = request.copy(referenceImageUri = null, resultUrl = request.resultUrl?.let(::remoteVideoUrl))
        var callProviderId = request.providerId
        var callModelId = request.modelId
        try {
            val provider = if (request.resultUrl == null) {
                selectedProvider ?: settings.getProviderById(request.providerId)
                    ?: error(context.getString(R.string.media_studio_no_video_provider))
            } else {
                null
            }
            provider?.let {
                check(it.enabled) { context.getString(R.string.agent_route_provider_disabled) }
                check(request.modelId !in it.hiddenModelIds) { context.getString(R.string.settings_video_gen_no_model) }
                if (request.requireAvailableModel && request.remoteTask == null) {
                    check(it.apiKey.isNotBlank()) { context.getString(R.string.agent_route_credentials_missing) }
                    check(it.models.any { model -> model.id == request.modelId && model.supportsVideoOutput() }) {
                        context.getString(R.string.settings_video_gen_no_model)
                    }
                }
                callProviderId = it.id
            }
            val refInput = if (request.resultUrl == null && request.remoteTask == null) {
                referenceForProvider(request.referenceImageUri, cachedRefPath)
            } else {
                null
            }
            val videoReq = submission ?: VideoGenRequest(
                prompt = request.prompt,
                model = request.modelId,
                // The Studio form sets seconds, so frame-based adapters should derive the frame count.
                numFrames = 0,
                duration = request.duration,
                resolution = request.resolution,
                aspectRatio = request.aspectRatio,
                referenceImages = listOfNotNull(refInput?.takeIf { it.isNotBlank() }),
            )
            val attempt = currentCoroutineContext()[Job]
            val onProgress: (Long) -> Unit = { elapsedSec ->
                scope.launch {
                    lifecycleMutex.withLock {
                        if (attempt?.isActive != true || activeJobs[taskId] !== attempt) return@withLock
                        dao.updateTaskProgress(taskId, elapsedSec.toInt(), System.currentTimeMillis())
                    }
                }
            }
            if (workflowPermit?.invoke() == false) throw CancellationException("Workflow video access withdrawn")
            val videoUrl = request.resultUrl ?: if (request.remoteTask != null) {
                // 查询已提交的远端任务不占付费提交许可。
                videoGenerationService.resumeVideo(requireNotNull(provider), videoReq, request.remoteTask, onProgress).getOrThrow()
            } else {
                val submittingProvider = requireNotNull(provider)
                // 许可在标记 submissionPending 之前获取：排队中被取消的任务仍保持“未提交”，可重试。
                generationLimiter.withPermit(submittingProvider.id) {
                    // 排队期间工作流可能已撤权，与图片分支一样在写入提交标记前重新确认。
                    if (workflowPermit?.invoke() == false) throw CancellationException("Workflow video access withdrawn")
                    persistedRequest = persistedRequest.copy(submissionPending = true)
                    check(dao.updateRunningTaskParams(taskId, AppJson.encodeToString(StudioVideoRequest.serializer(), persistedRequest), System.currentTimeMillis()) == 1) {
                        "视频任务已取消或删除"
                    }
                    currentCoroutineContext().ensureActive()
                    videoGenerationService.generateVideo(
                        providerConfig = submittingProvider,
                        request = videoReq,
                        onProgress = onProgress,
                        onSubmitted = { reference ->
                            persistedRequest = persistedRequest.copy(remoteTask = reference, submissionPending = false)
                            saveVideoCheckpoint(taskId, persistedRequest)
                        },
                    ).getOrThrow()
                }
            }
            check(
                request.workflowRequestHash == null || isWorkflowProviderMedia(videoUrl),
            ) { "Video provider did not return external media" }
            val downloadUrl = remoteVideoUrl(videoUrl)
            persistedRequest = persistedRequest.copy(
                resultUrl = downloadUrl,
                submissionPending = if (downloadUrl != null || persistedRequest.remoteTask != null) false else null,
            )
            saveVideoCheckpoint(taskId, persistedRequest)
            if (workflowPermit?.invoke() == false) throw CancellationException("Workflow video access withdrawn")

            val now = System.currentTimeMillis()
            val assetId = beginPublication(attempts)
            val stored = storage.persistVideo(videoUrl, assetId)
                ?: error(context.getString(R.string.media_studio_video_save_failed))
            val asset = MediaGenAssetEntity(
                id = assetId,
                taskId = taskId,
                kind = MediaGenTaskEntity.KIND_VIDEO,
                localPath = stored.localPath,
                thumbnailPath = stored.thumbnailPath,
                remoteUrl = stored.remoteUrl ?: downloadUrl,
                mimeType = stored.mimeType,
                width = stored.width,
                height = stored.height,
                durationMs = stored.durationMs,
                prompt = request.prompt,
                modelId = request.modelId,
                providerId = request.providerId,
                paramsJson = assetParamsJson
                    ?: AppJson.encodeToString(
                        StudioVideoRequest.serializer(),
                        request.copy(referenceImageUri = null, remoteTask = null, resultUrl = null, submissionPending = null),
                    ),
                createdAt = now,
            )
            if (!publishAssets(taskId, listOf(asset), now, committedAssets)) return null
            io.zer0.muse.data.routing.ModelCallHealthStore.recordSuccess(
                providerId = callProviderId,
                modelId = callModelId,
                role = io.zer0.muse.data.routing.ModelCallRole.VIDEO,
            )
            return "file://${stored.localPath}"
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                dao.finishRunningTask(taskId, MediaGenTaskEntity.STATUS_CANCELLED, null, System.currentTimeMillis())
            }
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "runVideoJob failed taskId=$taskId: ${e.message}")
            io.zer0.muse.data.routing.ModelCallHealthStore.recordFailure(
                providerId = callProviderId,
                modelId = callModelId,
                role = io.zer0.muse.data.routing.ModelCallRole.VIDEO,
                errorKind = e::class.simpleName,
                errorText = e.message,
            )
            dao.finishRunningTask(
                id = taskId,
                status = MediaGenTaskEntity.STATUS_FAILED,
                errorMessage = if (persistedRequest.submissionPending == true && persistedRequest.remoteTask == null) {
                    context.getString(R.string.media_studio_submission_unknown)
                } else {
                    e.message ?: context.getString(R.string.err_chat_unknown)
                },
                updatedAt = System.currentTimeMillis(),
            )
            return null
        } finally {
            settlePublications(attempts, committedAssets)
        }
    }

    private suspend fun saveVideoCheckpoint(taskId: String, request: StudioVideoRequest) {
        withContext(NonCancellable) {
            val payload = AppJson.encodeToString(StudioVideoRequest.serializer(), request)
            check(dao.checkpointVideoTask(taskId, payload, System.currentTimeMillis()) == 1) { "视频任务已删除" }
        }
        currentCoroutineContext().ensureActive()
    }

    companion object {
        private const val TAG = "MediaGenerationManager"
        private const val IMAGE_RETRY_WINDOW_MS = 15 * 60 * 1_000L
        private const val MAX_IMAGE_RETRY_TASKS = 16
        private const val MAX_IMAGE_RETRY_LINKS = 32
        private const val MAX_IMAGE_RETRY_URL_LENGTH = 8_192
    }
}

private fun referencesMediaPath(value: String, original: File): Boolean {
    val localPath = when {
        value.startsWith("file://", ignoreCase = true) -> Uri.parse(value).path
        File(value).isAbsolute -> value
        else -> return false
    }
    // Older messages interpolated the raw path into a file URI, including characters URI parsing may strip.
    return localPath?.let { File(it).canonicalFile == original } == true ||
        (value.startsWith("file://") && File(value.removePrefix("file://")).canonicalFile == original)
}
