package io.zer0.muse.data.media

import java.io.File

/**
 * 媒体生成任务的五阶段生命周期与异常终态。
 */
enum class MediaJobStage {
    /** 远端服务已接纳请求并返回或确认了任务。 */
    ACCEPTED,

    /** 远端正在生成媒体内容。 */
    GENERATING,

    /** 生成结果正在下载到本机。 */
    DOWNLOADING,

    /** 结果已落盘并完成校验。 */
    SAVED,

    /** 网络中断或重启导致远端状态未明，恢复时必须先查原任务，不可盲目重提。 */
    UNKNOWN_REMOTE_STATE,

    /** 远端或本地明确返回失败。 */
    FAILED,

    /** 用户主动取消。 */
    CANCELLED,
}

/**
 * 明确的媒体生成输出类型，将图像、视频与独立音频生成区分开，不与朗读播报混淆。
 */
enum class GeneratedMediaKind {
    IMAGE,
    VIDEO,
    AUDIO,
}

/**
 * 稳定媒体资产引用，区分云端状态与本机源文件可用性，不以缩略图充当已完成资产。
 */
data class LocalMediaAssetRef(
    val assetId: String,
    val localPath: String?,
    val remoteUrl: String?,
    val cloudSaved: Boolean,
    val localSaved: Boolean,
    val localFileExists: Boolean,
    val thumbnailOnly: Boolean = false,
) {
    /** 本机原文件真实存在且不是仅缩略图占位时，才视为本地完整可用。 */
    val isLocallyUsable: Boolean
        get() = localSaved && localFileExists && !localPath.isNullOrBlank() && !thumbnailOnly
}

/**
 * 不可变生成参数快照：切换全局模型或默认参数后，历史作品保留当时真实参数不变。
 */
data class MediaGenerationParams(
    val providerId: String,
    val modelId: String,
    val mediaKind: GeneratedMediaKind,
    val prompt: String,
    val aspectRatio: String? = null,
    val durationSec: Int? = null,
    val referenceAssetIds: List<String> = emptyList(),
    val extraParams: Map<String, String> = emptyMap(),
)

/**
 * 媒体生成任务记录，显式关联会话、远端任务、本地资产与真实生成参数。
 */
data class MediaGenerationJobRecord(
    val jobId: String,
    val sourceSessionId: String,
    val remoteJobId: String?,
    val localAssetRef: LocalMediaAssetRef?,
    val generationParams: MediaGenerationParams,
    val stage: MediaJobStage,
    val submittedToRemote: Boolean,
    val updatedAtMs: Long,
    val failureReason: String? = null,
)

/**
 * 断网重连或应用重启后的任务对账动作。
 */
sealed interface MediaReconnectAction {
    /** 远端已接纳或状态未知：只查询既有远端任务，禁止重新提交计费请求。 */
    data class QueryExistingRemoteJob(
        val jobId: String,
        val remoteJobId: String?,
        val currentStage: MediaJobStage,
        val allowResubmit: Boolean = false,
    ) : MediaReconnectAction

    /** 本地资产完整可用，无需重复拉取或生成。 */
    data class AlreadySaved(
        val jobId: String,
        val assetRef: LocalMediaAssetRef,
    ) : MediaReconnectAction

    /** 来源文件已被删除或移动，提示资源失效，不将缩略图当作完成态。 */
    data class LocalAssetInvalidated(
        val jobId: String,
        val assetRef: LocalMediaAssetRef?,
        val canRedownloadFromCloud: Boolean,
    ) : MediaReconnectAction

    /** 明确失败或取消的任务：保留草稿等待用户显式重试，不在重启时自动重提交。 */
    data class AwaitExplicitUserRetry(
        val jobId: String,
        val preserveDraftParams: MediaGenerationParams,
        val allowAutoResubmit: Boolean = false,
    ) : MediaReconnectAction
}

/**
 * 断网重连/应用重启时的媒体任务对账规则。
 *
 * 凡是已提交远端（[MediaJobStage.ACCEPTED]、[MediaJobStage.GENERATING]、
 * [MediaJobStage.DOWNLOADING]、[MediaJobStage.UNKNOWN_REMOTE_STATE]，或持有非空 remoteJobId），
 * 恢复后只能查询既有远端任务，严禁重复提交造成二次扣费。
 */
fun reconcileMediaJobOnReconnect(job: MediaGenerationJobRecord): MediaReconnectAction {
    return when (job.stage) {
        MediaJobStage.ACCEPTED,
        MediaJobStage.GENERATING,
        MediaJobStage.DOWNLOADING,
        MediaJobStage.UNKNOWN_REMOTE_STATE,
        -> MediaReconnectAction.QueryExistingRemoteJob(
            jobId = job.jobId,
            remoteJobId = job.remoteJobId,
            currentStage = job.stage,
            allowResubmit = false,
        )

        MediaJobStage.SAVED -> {
            val ref = job.localAssetRef
            if (ref != null && ref.isLocallyUsable) {
                MediaReconnectAction.AlreadySaved(jobId = job.jobId, assetRef = ref)
            } else {
                MediaReconnectAction.LocalAssetInvalidated(
                    jobId = job.jobId,
                    assetRef = ref,
                    canRedownloadFromCloud = ref?.cloudSaved == true && !ref.remoteUrl.isNullOrBlank(),
                )
            }
        }

        MediaJobStage.FAILED,
        MediaJobStage.CANCELLED,
        -> {
            if (job.submittedToRemote && !job.remoteJobId.isNullOrBlank() && job.failureReason == "NETWORK_LOST_AFTER_SUBMIT") {
                MediaReconnectAction.QueryExistingRemoteJob(
                    jobId = job.jobId,
                    remoteJobId = job.remoteJobId,
                    currentStage = MediaJobStage.UNKNOWN_REMOTE_STATE,
                    allowResubmit = false,
                )
            } else {
                MediaReconnectAction.AwaitExplicitUserRetry(
                    jobId = job.jobId,
                    preserveDraftParams = job.generationParams,
                    allowAutoResubmit = false,
                )
            }
        }
    }
}

/**
 * 批量媒体生成任务中的单个槽位。
 */
data class MediaBatchSlot(
    val slotIndex: Int,
    val stage: MediaJobStage,
    val remoteJobId: String? = null,
    val localAssetRef: LocalMediaAssetRef? = null,
    val failureReason: String? = null,
)

/**
 * 批量媒体生成部分重试计划：仅重试真正缺失或失败的槽位，不重复提交已完成或状态未明的槽位。
 */
data class BatchMediaRetryPlan(
    val batchJobId: String,
    val completedSlotIndices: List<Int>,
    val queryExistingSlotIndices: List<Int>,
    val retrySlotIndices: List<Int>,
    val redownloadSlotIndices: List<Int>,
)

fun planBatchMediaRetry(
    batchJobId: String,
    slots: List<MediaBatchSlot>,
): BatchMediaRetryPlan {
    val completed = mutableListOf<Int>()
    val queryExisting = mutableListOf<Int>()
    val retry = mutableListOf<Int>()
    val redownload = mutableListOf<Int>()

    for (slot in slots.sortedBy { it.slotIndex }) {
        when (slot.stage) {
            MediaJobStage.SAVED -> {
                val ref = slot.localAssetRef
                when {
                    ref != null && ref.isLocallyUsable -> completed.add(slot.slotIndex)
                    ref != null && ref.cloudSaved && !ref.remoteUrl.isNullOrBlank() -> redownload.add(slot.slotIndex)
                    else -> retry.add(slot.slotIndex)
                }
            }

            MediaJobStage.ACCEPTED,
            MediaJobStage.GENERATING,
            MediaJobStage.DOWNLOADING,
            MediaJobStage.UNKNOWN_REMOTE_STATE,
            -> queryExisting.add(slot.slotIndex)

            MediaJobStage.FAILED,
            MediaJobStage.CANCELLED,
            -> retry.add(slot.slotIndex)
        }
    }

    return BatchMediaRetryPlan(
        batchJobId = batchJobId,
        completedSlotIndices = completed,
        queryExistingSlotIndices = queryExisting,
        retrySlotIndices = retry,
        redownloadSlotIndices = redownload,
    )
}

/**
 * 生成媒体与依赖能力前置检查：模型不支持输入图片引导、缺少音频生成能力或外部 CLI 缺失/未登录时，
 * 返回可执行修复指引并保留草稿，绝不伪造成功结果。
 */
data class MediaCapabilityCheckInput(
    val requestedKind: GeneratedMediaKind,
    val modelSupportsRequestedKind: Boolean,
    val requiresReferenceImage: Boolean,
    val modelSupportsReferenceImage: Boolean,
    val usesExternalCli: Boolean = false,
    val externalCliInstalled: Boolean = true,
    val externalCliLoggedIn: Boolean = true,
    val isTextOnlyModelReceivingImage: Boolean = false,
)

enum class MediaCapabilityBlockReason {
    MODEL_DOES_NOT_SUPPORT_MEDIA_KIND,
    REFERENCE_IMAGE_NOT_SUPPORTED,
    EXTERNAL_CLI_MISSING,
    EXTERNAL_CLI_NOT_LOGGED_IN,
    TEXT_MODEL_REJECTED_IMAGE_INPUT,
}

sealed interface MediaCapabilityCheckResult {
    data object Allowed : MediaCapabilityCheckResult
    data class Blocked(
        val reason: MediaCapabilityBlockReason,
        val preserveDraft: Boolean = true,
        val countAsSuccess: Boolean = false,
    ) : MediaCapabilityCheckResult
}

fun checkMediaGenerationCapability(input: MediaCapabilityCheckInput): MediaCapabilityCheckResult {
    return when {
        input.isTextOnlyModelReceivingImage -> MediaCapabilityCheckResult.Blocked(
            reason = MediaCapabilityBlockReason.TEXT_MODEL_REJECTED_IMAGE_INPUT,
        )
        input.usesExternalCli && !input.externalCliInstalled -> MediaCapabilityCheckResult.Blocked(
            reason = MediaCapabilityBlockReason.EXTERNAL_CLI_MISSING,
        )
        input.usesExternalCli && !input.externalCliLoggedIn -> MediaCapabilityCheckResult.Blocked(
            reason = MediaCapabilityBlockReason.EXTERNAL_CLI_NOT_LOGGED_IN,
        )
        !input.modelSupportsRequestedKind -> MediaCapabilityCheckResult.Blocked(
            reason = MediaCapabilityBlockReason.MODEL_DOES_NOT_SUPPORT_MEDIA_KIND,
        )
        input.requiresReferenceImage && !input.modelSupportsReferenceImage -> MediaCapabilityCheckResult.Blocked(
            reason = MediaCapabilityBlockReason.REFERENCE_IMAGE_NOT_SUPPORTED,
        )
        else -> MediaCapabilityCheckResult.Allowed
    }
}

/**
 * 清理候选项：用于资源目录「生成文件」筛选、体积统计与清理预览。
 */
data class GeneratedMediaCleanupCandidate(
    val assetId: String,
    val sizeBytes: Long,
    val ageDays: Int,
    val isGeneratedAsset: Boolean,
    val referencedBySessionIds: Set<String> = emptySet(),
    val referencedByKnowledgeDocIds: Set<String> = emptySet(),
    val isExportedByUser: Boolean = false,
    val isCurrentlyInUse: Boolean = false,
)

data class MediaCleanupPolicy(
    val retentionDays: Int = 7,
    val generatedAssetsOnly: Boolean = true,
    val protectExportedAssets: Boolean = true,
)

enum class MediaProtectionReason {
    REFERENCED_BY_SESSION,
    REFERENCED_BY_KNOWLEDGE_DOC,
    CURRENTLY_IN_USE,
    EXPORTED_BY_USER,
    WITHIN_RETENTION_WINDOW,
    NOT_GENERATED_ASSET,
}

data class ProtectedMediaEntry(
    val assetId: String,
    val sizeBytes: Long,
    val reasons: Set<MediaProtectionReason>,
)

/**
 * 清理预览结果：精确列出可回收项与受保护项的数量及字节数，供执行阶段严格按预览名单清理。
 */
data class MediaCleanupPreview(
    val reclaimableAssetIds: List<String>,
    val reclaimableCount: Int,
    val reclaimableBytes: Long,
    val protectedEntries: List<ProtectedMediaEntry>,
    val protectedCount: Int,
    val protectedBytes: Long,
)

fun buildMediaCleanupPreview(
    candidates: List<GeneratedMediaCleanupCandidate>,
    policy: MediaCleanupPolicy = MediaCleanupPolicy(),
): MediaCleanupPreview {
    val reclaimableIds = mutableListOf<String>()
    var reclaimableBytes = 0L
    val protectedList = mutableListOf<ProtectedMediaEntry>()
    var protectedBytes = 0L

    for (item in candidates) {
        val safeSize = item.sizeBytes.coerceAtLeast(0L)
        val reasons = linkedSetOf<MediaProtectionReason>()

        if (policy.generatedAssetsOnly && !item.isGeneratedAsset) {
            reasons.add(MediaProtectionReason.NOT_GENERATED_ASSET)
        }
        if (item.referencedBySessionIds.isNotEmpty()) {
            reasons.add(MediaProtectionReason.REFERENCED_BY_SESSION)
        }
        if (item.referencedByKnowledgeDocIds.isNotEmpty()) {
            reasons.add(MediaProtectionReason.REFERENCED_BY_KNOWLEDGE_DOC)
        }
        if (item.isCurrentlyInUse) {
            reasons.add(MediaProtectionReason.CURRENTLY_IN_USE)
        }
        if (policy.protectExportedAssets && item.isExportedByUser) {
            reasons.add(MediaProtectionReason.EXPORTED_BY_USER)
        }
        if (item.ageDays < policy.retentionDays) {
            reasons.add(MediaProtectionReason.WITHIN_RETENTION_WINDOW)
        }

        if (reasons.isEmpty()) {
            reclaimableIds.add(item.assetId)
            reclaimableBytes += safeSize
        } else {
            protectedList.add(
                ProtectedMediaEntry(
                    assetId = item.assetId,
                    sizeBytes = safeSize,
                    reasons = reasons,
                ),
            )
            protectedBytes += safeSize
        }
    }

    return MediaCleanupPreview(
        reclaimableAssetIds = reclaimableIds,
        reclaimableCount = reclaimableIds.size,
        reclaimableBytes = reclaimableBytes,
        protectedEntries = protectedList,
        protectedCount = protectedList.size,
        protectedBytes = protectedBytes,
    )
}

/**
 * 严格按预览清单执行清理，确保实际删除集合与清理预览完全一致。
 */
data class MediaCleanupExecutionResult(
    val deletedAssetIds: List<String>,
    val retainedAssetIds: List<String>,
    val freedBytes: Long,
)

fun applyMediaCleanupPreview(
    candidates: List<GeneratedMediaCleanupCandidate>,
    preview: MediaCleanupPreview,
): MediaCleanupExecutionResult {
    val allowedToDelete = preview.reclaimableAssetIds.toSet()
    val deleted = mutableListOf<String>()
    val retained = mutableListOf<String>()
    var freed = 0L

    for (item in candidates) {
        if (item.assetId in allowedToDelete) {
            deleted.add(item.assetId)
            freed += item.sizeBytes.coerceAtLeast(0L)
        } else {
            retained.add(item.assetId)
        }
    }

    return MediaCleanupExecutionResult(
        deletedAssetIds = deleted,
        retainedAssetIds = retained,
        freedBytes = freed,
    )
}

/**
 * 媒体预览无障碍（TalkBack）播报状态。
 */
enum class MediaPreviewPlaybackState {
    PLAYING,
    PAUSED,
    STOPPED,
    BUFFERING,
    STATIC_IMAGE,
}

data class MediaPreviewAccessibilityInput(
    val mediaKind: GeneratedMediaKind,
    val indexOneBased: Int,
    val totalCount: Int,
    val durationMs: Long? = null,
    val playbackState: MediaPreviewPlaybackState,
    val title: String? = null,
)

/**
 * 生成面向 TalkBack 的统一预览状态文本，包含位置（第几项/总数）、媒体类型、时长与播放状态。
 */
fun formatMediaPreviewAccessibilityStatus(input: MediaPreviewAccessibilityInput): String {
    val safeTotal = input.totalCount.coerceAtLeast(1)
    val safeIndex = input.indexOneBased.coerceIn(1, safeTotal)
    val kindLabel = when (input.mediaKind) {
        GeneratedMediaKind.IMAGE -> "图片"
        GeneratedMediaKind.VIDEO -> "视频"
        GeneratedMediaKind.AUDIO -> "音频"
    }
    val stateLabel = when (input.playbackState) {
        MediaPreviewPlaybackState.PLAYING -> "正在播放"
        MediaPreviewPlaybackState.PAUSED -> "已暂停"
        MediaPreviewPlaybackState.STOPPED -> "已停止"
        MediaPreviewPlaybackState.BUFFERING -> "缓冲中"
        MediaPreviewPlaybackState.STATIC_IMAGE -> "静态预览"
    }

    val parts = mutableListOf<String>()
    parts.add("$kindLabel，第 $safeIndex 项，共 $safeTotal 项")
    if (!input.title.isNullOrBlank()) {
        parts.add(input.title.trim())
    }
    if (input.mediaKind != GeneratedMediaKind.IMAGE && input.durationMs != null && input.durationMs >= 0L) {
        parts.add("时长 ${formatDurationCompact(input.durationMs)}")
    }
    parts.add(stateLabel)
    return parts.joinToString("，")
}

private fun formatDurationCompact(durationMs: Long): String {
    val totalSec = durationMs / 1000L
    val hours = totalSec / 3600L
    val minutes = (totalSec % 3600L) / 60L
    val seconds = totalSec % 60L
    val mm = minutes.toString().padStart(2, '0')
    val ss = seconds.toString().padStart(2, '0')
    return if (hours > 0L) {
        "$hours:$mm:$ss"
    } else {
        "$mm:$ss"
    }
}

/** 媒体落位三分：成品原件、编辑副本、临时缓存。清缓存只能动第三类。 */
enum class MediaArtifactKind {
    ORIGINAL,
    EDIT_COPY,
    TEMP_CACHE,
}

enum class MediaStorageRoot {
    ORIGINALS,
    EDITS,
    CACHE,
}

/**
 * 一件媒体文件的落位描述：给详情页看「参数 / 源文件 / 生成记录 / 存储位置」。
 */
data class MediaArtifactDescriptor(
    val artifactId: String,
    val kind: MediaArtifactKind,
    val mediaKind: GeneratedMediaKind,
    val storageRoot: MediaStorageRoot,
    val storagePath: String?,
    val sizeBytes: Long,
    /** 源文件：编辑副本指向原件，原件指向采用的参考素材 id。 */
    val originArtifactId: String? = null,
    val referenceAssetIds: List<String> = emptyList(),
    val generationParams: MediaGenerationParams? = null,
    val generatedAtMs: Long = 0L,
    /** 引用它的历史消息 id；有引用就不算无主缓存。 */
    val messageReferenceIds: Set<String> = emptySet(),
    val isCurrentSelection: Boolean = false,
)

/** 详情页展示用的描述：与媒体种类、存储位置、源文件、参数直接对应。 */
data class MediaArtifactDetail(
    val artifactId: String,
    val mediaKind: GeneratedMediaKind,
    val kind: MediaArtifactKind,
    val storageLocation: String,
    val sourceDescription: String,
    val parameterSummary: String,
    val generatedAtMs: Long,
    /** 清缓存后仍能打开（原件与编辑副本）。 */
    val survivesCacheClear: Boolean,
)

fun describeMediaArtifact(artifact: MediaArtifactDescriptor): MediaArtifactDetail {
    val location = when {
        artifact.storagePath.isNullOrBlank() -> "${artifact.storageRoot.name}（未落盘）"
        else -> "${artifact.storageRoot.name}：${artifact.storagePath}"
    }
    val source = when (artifact.kind) {
        MediaArtifactKind.ORIGINAL -> {
            val refs = artifact.referenceAssetIds.filter(String::isNotBlank)
            if (refs.isEmpty()) "原始生成文件" else "原始生成文件，参考素材：${refs.joinToString(", ")}"
        }
        MediaArtifactKind.EDIT_COPY ->
            "编辑副本，原件：${artifact.originArtifactId?.takeIf(String::isNotBlank) ?: "未知"}"
        MediaArtifactKind.TEMP_CACHE ->
            "临时缓存，可从源重建：${artifact.originArtifactId?.takeIf(String::isNotBlank) ?: "未知"}"
    }
    val parameters = artifact.generationParams?.let { p ->
        buildString {
            append("${p.providerId}/${p.modelId} · ${p.mediaKind.name}")
            if (!p.aspectRatio.isNullOrBlank()) append(" · 比例 ${p.aspectRatio}")
            if (p.durationSec != null) append(" · 时长 ${p.durationSec} 秒")
            if (p.referenceAssetIds.isNotEmpty()) append(" · 参考 ${p.referenceAssetIds.size} 张")
        }
    } ?: "无生成参数记录"
    return MediaArtifactDetail(
        artifactId = artifact.artifactId,
        mediaKind = artifact.mediaKind,
        kind = artifact.kind,
        storageLocation = location,
        sourceDescription = source,
        parameterSummary = parameters,
        generatedAtMs = artifact.generatedAtMs,
        survivesCacheClear = artifact.kind != MediaArtifactKind.TEMP_CACHE,
    )
}

/** 清缓存结果：只回收临时缓存，成品原件与编辑副本永不在名单里。 */
data class MediaCacheClearPlan(
    val removableArtifactIds: List<String>,
    val keptOriginals: List<String>,
    val keptEditCopies: List<String>,
    val keptReferencedCache: List<String>,
)

fun planMediaCacheClear(artifacts: List<MediaArtifactDescriptor>): MediaCacheClearPlan {
    val removable = mutableListOf<String>()
    val originals = mutableListOf<String>()
    val edits = mutableListOf<String>()
    val referenced = mutableListOf<String>()
    for (artifact in artifacts) {
        when (artifact.kind) {
            MediaArtifactKind.ORIGINAL -> originals.add(artifact.artifactId)
            MediaArtifactKind.EDIT_COPY -> edits.add(artifact.artifactId)
            MediaArtifactKind.TEMP_CACHE -> {
                if (artifact.messageReferenceIds.isNotEmpty() || artifact.isCurrentSelection) {
                    referenced.add(artifact.artifactId)
                } else {
                    removable.add(artifact.artifactId)
                }
            }
        }
    }
    return MediaCacheClearPlan(
        removableArtifactIds = removable,
        keptOriginals = originals,
        keptEditCopies = edits,
        keptReferencedCache = referenced,
    )
}

/** 切库结果：切库前已存在的作品留在原库，只有切库之后新生成的文件写进新库。 */
data class MediaLibrarySwitchPlan(
    val newLibraryId: String,
    val stayInPreviousLibrary: List<String>,
    val newLibraryReceives: List<String>,
)

fun planMediaLibrarySwitch(
    newLibraryId: String,
    artifacts: List<MediaArtifactDescriptor>,
    cutoverAtMs: Long,
): MediaLibrarySwitchPlan {
    val stay = artifacts.filter { it.generatedAtMs <= cutoverAtMs }.map { it.artifactId }
    val incoming = artifacts.filter { it.generatedAtMs > cutoverAtMs }.map { it.artifactId }
    return MediaLibrarySwitchPlan(
        newLibraryId = newLibraryId,
        stayInPreviousLibrary = stay,
        newLibraryReceives = incoming,
    )
}

/** 把 file:// URI 或绝对路径统一成可比较的规范路径；无法解析时返回 null。 */
fun canonicalMediaPath(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val path = if (trimmed.startsWith("file:")) {
        val uriPath = runCatching { java.net.URI(trimmed).path }.getOrNull() ?: trimmed.removePrefix("file://")
        if (uriPath.length >= 3 && uriPath[0] == '/' && uriPath[2] == ':') uriPath.substring(1) else uriPath
    } else {
        trimmed
    }
    return path.takeIf(String::isNotBlank)?.let { runCatching { File(it).canonicalPath }.getOrNull() }
}

/**
 * H69：清缓存只能删缓存根目录里的普通临时文件。
 * 成品原件、编辑副本、在用草稿与仍被引用的路径都不在可删名单里。
 */
fun canDeleteMediaCacheFile(
    cacheRoots: List<File>,
    candidate: File,
    retainedPaths: Set<String>,
    referencedPaths: Set<String> = emptySet(),
): Boolean {
    if (!candidate.isFile) return false
    val canonical = runCatching { candidate.canonicalFile }.getOrNull() ?: return false
    val insideCacheRoot = cacheRoots.any { root ->
        val canonicalRoot = runCatching { root.canonicalFile }.getOrNull() ?: return@any false
        canonicalRoot != canonical && canonical.parentFile == canonicalRoot
    }
    if (!insideCacheRoot) return false
    val path = canonical.absolutePath
    if (path in retainedPaths.mapNotNullTo(mutableSetOf<String>()) { canonicalMediaPath(it) }) return false
    return path !in referencedPaths.mapNotNullTo(mutableSetOf<String>()) { canonicalMediaPath(it) }
}
