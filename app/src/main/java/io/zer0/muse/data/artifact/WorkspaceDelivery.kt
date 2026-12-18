package io.zer0.muse.data.artifact

import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.workspace.WorkspaceFileAccess
import io.zer0.muse.workspace.WorkspaceFileGrantState
import io.zer0.muse.workspace.WorkspaceHistoryPoint
import io.zer0.muse.workspace.WorkspaceManager
import io.zer0.muse.workspace.WorkspaceMount
import io.zer0.muse.workspace.WorkspaceOutputComparison
import io.zer0.muse.workspace.WorkspacePathParser
import io.zer0.muse.workspace.WorkspaceTextRevision
import io.zer0.muse.workspace.compareWorkspaceOutput
import io.zer0.muse.workspace.isWorkspaceSha256Hex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/** 工作区文件只在本机工作区里交付；跨设备来源需要另记主机。 */
internal const val WORKSPACE_DELIVERY_LOCAL_HOST = "local"

/** 复核时允许读入内存的上限；更大的交付文件不做整份复核。 */
internal const val MAX_VERIFIED_DELIVERY_BYTES: Long = 20L * 1024 * 1024

/** 交付时没有真实生成步骤/调用 ID 时的占位值。 */
internal const val WORKSPACE_DELIVERY_UNKNOWN_STEP = "unknown"

private const val TAG = "WorkspaceDelivery"

/**
 * 正式交付时随引用一起持久化的不可变记录。
 *
 * 只由交付时的引用字段计算得出，不含用户文件内容；旧卡片没有摘要时不生成。
 */
@Serializable
internal data class WorkspaceFileDelivery(
    val sha256: String,
    val sizeBytes: Long,
    val mountId: String,
    val relativePath: String,
    val fileName: String,
    val mimeType: String,
    val step: String,
    val version: String,
) {
    companion object {
        /** 由一次交付写入的引用字段与真实生成步骤生成；没有合法摘要或大小为负时返回 null。 */
        fun of(
            path: String,
            fileName: String,
            mimeType: String,
            sizeBytes: Long,
            contentSha256: String?,
            step: String?,
        ): WorkspaceFileDelivery? {
            val digest = contentSha256?.lowercase()?.takeIf { isWorkspaceSha256Hex(it) } ?: return null
            if (sizeBytes < 0) return null
            val (mountId, relativePath) = workspaceDeliveryLocation(path)
            return WorkspaceFileDelivery(
                sha256 = digest,
                sizeBytes = sizeBytes,
                mountId = mountId,
                relativePath = relativePath,
                fileName = fileName,
                mimeType = mimeType,
                step = step?.trim()?.takeIf(String::isNotEmpty) ?: WORKSPACE_DELIVERY_UNKNOWN_STEP,
                version = "$digest:$sizeBytes",
            )
        }
    }
}

internal fun deliverySnapshot(
    path: String,
    fileName: String,
    mimeType: String,
    sizeBytes: Long,
    contentSha256: String?,
    step: String?,
): WorkspaceFileDelivery? = WorkspaceFileDelivery.of(path, fileName, mimeType, sizeBytes, contentSha256, step)

/**
 * 一次正式交付固定下来的事实：不可变摘要、大小、出处、生成格式和可复核版本。
 *
 * 摘要与大小优先取交付时随引用写入的 [WorkspaceFileArtifact.delivery]，旧卡片回落到引用字段；
 * 出处取自交付出处与卡片所在会话/消息，不复制用户文件内容。
 */
internal data class WorkspaceDeliveryRecord(
    val artifactId: String,
    val sessionId: String,
    val messageId: String,
    val sourceHost: String,
    val mountId: String,
    val relativePath: String,
    val fileName: String,
    val mimeType: String,
    val digestSha256: String?,
    val sizeBytes: Long,
    val step: String,
    val deliveredAtEpochMs: Long,
) {
    val hasDigest: Boolean get() = digestSha256?.let { isWorkspaceSha256Hex(it) } == true

    /** 可复核版本标识：摘要与长度的组合，同名等长替换不会得到同一个 [versionKey]。 */
    val versionKey: String? get() = digestSha256?.takeIf { isWorkspaceSha256Hex(it) }?.let { "$it:$sizeBytes" }
}

/** 从交付记录与卡片还原复核用事实；旧卡片没有摘要时 [WorkspaceDeliveryRecord.hasDigest] 为 false。 */
internal fun workspaceDeliveryRecord(artifact: ArtifactEntity, file: WorkspaceFileArtifact): WorkspaceDeliveryRecord {
    val (pathMountId, pathRelative) = workspaceDeliveryLocation(file.path)
    val delivery = file.delivery
    return WorkspaceDeliveryRecord(
        artifactId = artifact.id,
        sessionId = artifact.sessionId,
        messageId = artifact.messageId,
        sourceHost = WORKSPACE_DELIVERY_LOCAL_HOST,
        mountId = delivery?.mountId ?: pathMountId,
        relativePath = delivery?.relativePath ?: pathRelative,
        fileName = file.fileName,
        mimeType = file.mimeType,
        digestSha256 = (delivery?.sha256 ?: file.contentSha256)?.lowercase(),
        sizeBytes = delivery?.sizeBytes ?: file.sizeBytes,
        step = file.generationStep?.trim()?.takeIf(String::isNotEmpty)
            ?: delivery?.step ?: WORKSPACE_DELIVERY_UNKNOWN_STEP,
        deliveredAtEpochMs = artifact.createdAt,
    )
}

/** 把展示路径拆成挂载标识与挂载内相对路径，与工具执行时的前缀解析保持一致。 */
internal fun workspaceDeliveryLocation(path: String): Pair<String, String> {
    val trimmed = path.trim()
    val explicit = trimmed.substringBefore(WorkspacePathParser.PREFIX_SEPARATOR, "")
        .takeIf { WorkspaceMount.isValidId(it) }
    val parsed = WorkspacePathParser.parse(trimmed, setOfNotNull(explicit, WorkspacePathParser.DEFAULT_MOUNT_ID))
    return (parsed.mountId ?: WorkspacePathParser.DEFAULT_MOUNT_ID) to parsed.relative
}

/** 现有工作区历史里保留的可复用版本（原文存于版本历史，不另作文件副本）。 */
internal data class WorkspaceDeliveryHistoryVersion(
    val revisionId: String,
    val point: WorkspaceHistoryPoint,
)

/** 无法核对交付版本的原因。 */
internal enum class WorkspaceDeliveryUnverifiedKind {
    /** 旧卡片没有记录摘要。 */
    LEGACY,

    /** 移动记录待恢复。 */
    PENDING_MOVE,

    /** 超过整份复核上限。 */
    OVERSIZED,

    /** 读取或目录状态暂时无法核对。 */
    UNAVAILABLE,
}

/** 打开/复核工作区文件时重新核对的结论。 */
internal sealed interface WorkspaceDeliveryReview {
    val record: WorkspaceDeliveryRecord

    /** 当前文件与交付时的摘要、大小一致。 */
    data class Verified(override val record: WorkspaceDeliveryRecord) : WorkspaceDeliveryReview

    /** 同名文件内容已变化；[sameSize] 表示只是等长替换。 */
    data class Changed(
        override val record: WorkspaceDeliveryRecord,
        val sameSize: Boolean,
        val actualSizeBytes: Long?,
        val historyVersion: WorkspaceDeliveryHistoryVersion?,
    ) : WorkspaceDeliveryReview

    /** 原文件已不存在或已移动。 */
    data class Missing(
        override val record: WorkspaceDeliveryRecord,
        val historyVersion: WorkspaceDeliveryHistoryVersion?,
    ) : WorkspaceDeliveryReview

    /** 目录已移除、读取授权已撤回或会话不再可用该目录。 */
    data class PermissionRevoked(
        override val record: WorkspaceDeliveryRecord,
        val reason: String,
    ) : WorkspaceDeliveryReview

    /** 记录或读取状态无法核对交付版本。 */
    data class Unverified(
        override val record: WorkspaceDeliveryRecord,
        val kind: WorkspaceDeliveryUnverifiedKind,
        val reason: String,
    ) : WorkspaceDeliveryReview
}

/**
 * 重新核对一次工作区交付：先看目录与会话授权，再按交付摘要和大小比对当前文件。
 *
 * 只读入不超过交付大小的字节，不复制文件、不覆盖原文件；内容变化时到现有工作区历史里
 * 找与交付摘要一致的版本，供界面复用。授权撤回后不再读取文件。
 */
internal suspend fun reviewWorkspaceDelivery(
    workspace: WorkspaceManager,
    artifact: ArtifactEntity,
    file: WorkspaceFileArtifact,
): WorkspaceDeliveryReview = withContext(Dispatchers.IO) {
    val record = workspaceDeliveryRecord(artifact, file)
    val revoked = if (file.pendingMove != null) {
        null
    } else {
        workspaceDeliveryRevocation(workspace, record, workspaceDeliveryLocation(file.path).first, file.path)
    }
    when {
        file.pendingMove != null ->
            WorkspaceDeliveryReview.Unverified(record, WorkspaceDeliveryUnverifiedKind.PENDING_MOVE, "文件移动待恢复")
        revoked != null -> revoked
        else -> workspaceDeliveryContentReview(workspace, file, record)
    }
}

/** 目录已移除、读取能力被撤回、会话不再包含该目录或单文件临时授权失效时，不再读取文件。 */
private suspend fun workspaceDeliveryRevocation(
    workspace: WorkspaceManager,
    record: WorkspaceDeliveryRecord,
    mountId: String,
    path: String,
): WorkspaceDeliveryReview.PermissionRevoked? {
    val scope = workspace.sessionMountIds(record.sessionId)
    val mount = workspace.findMount(mountId)
    return when {
        mount == null -> WorkspaceDeliveryReview.PermissionRevoked(record, "源目录已移除")
        mount.removalPending || !mount.canRead ->
            WorkspaceDeliveryReview.PermissionRevoked(record, "目录读取授权已撤回")
        scope != null && mountId !in scope && scope.none { it.startsWith(WorkspaceFileAccess.SCOPE_PREFIX) } ->
            WorkspaceDeliveryReview.PermissionRevoked(record, "会话不再允许访问该目录")
        scope != null && scope.any { it.startsWith(WorkspaceFileAccess.SCOPE_PREFIX) } &&
            workspace.workspaceFileGrantState(record.sessionId, path) == WorkspaceFileGrantState.REVOKED ->
            WorkspaceDeliveryReview.PermissionRevoked(record, "单文件读取授权已撤回")
        else -> null
    }
}

private suspend fun workspaceDeliveryContentReview(
    workspace: WorkspaceManager,
    file: WorkspaceFileArtifact,
    record: WorkspaceDeliveryRecord,
): WorkspaceDeliveryReview {
    val digest = record.digestSha256
    if (digest == null || !isWorkspaceSha256Hex(digest) || record.sizeBytes < 0) {
        return WorkspaceDeliveryReview.Unverified(record, WorkspaceDeliveryUnverifiedKind.LEGACY, "未记录交付摘要")
    }
    if (record.sizeBytes > MAX_VERIFIED_DELIVERY_BYTES) {
        return WorkspaceDeliveryReview.Unverified(record, WorkspaceDeliveryUnverifiedKind.OVERSIZED, "交付文件超过复核上限")
    }
    val scope = workspace.sessionMountIds(record.sessionId)
    val bytes = resultOf { workspace.readPreviewBytes(file.path, record.sizeBytes.toInt(), scope) }
        .onError { _, error -> Logger.w(TAG, "无法读取交付文件", error) }
        .getOrNull()
    if (bytes == null) {
        val existing = resultOf { workspace.resolveExisting(file.path, scope) }
            .onError { _, error -> Logger.w(TAG, "无法确认交付文件是否存在", error) }
            .getOrNull()
        val historyVersion = findReusableDeliveryVersion(workspace, file, record)
        return if (existing != null) {
            WorkspaceDeliveryReview.Changed(record, sameSize = false, actualSizeBytes = null, historyVersion = historyVersion)
        } else {
            WorkspaceDeliveryReview.Missing(record, historyVersion)
        }
    }
    return when (compareWorkspaceOutput(bytes, record.sizeBytes, digest)) {
        WorkspaceOutputComparison.MATCH -> WorkspaceDeliveryReview.Verified(record)
        WorkspaceOutputComparison.DIFFERENT_SAME_SIZE -> WorkspaceDeliveryReview.Changed(
            record, sameSize = true, actualSizeBytes = bytes.size.toLong(),
            historyVersion = findReusableDeliveryVersion(workspace, file, record),
        )
        WorkspaceOutputComparison.DIFFERENT_SIZE -> WorkspaceDeliveryReview.Changed(
            record, sameSize = false, actualSizeBytes = bytes.size.toLong(),
            historyVersion = findReusableDeliveryVersion(workspace, file, record),
        )
    }
}

private suspend fun findReusableDeliveryVersion(
    workspace: WorkspaceManager,
    file: WorkspaceFileArtifact,
    record: WorkspaceDeliveryRecord,
): WorkspaceDeliveryHistoryVersion? {
    val digest = record.digestSha256 ?: return null
    val revisions = resultOf { workspace.workspaceTextHistory(file.path) }
        .onError { _, error -> Logger.w(TAG, "无法读取文件历史", error) }
        .getOrNull()
        .orEmpty()
    return matchDeliveryHistoryVersion(revisions, file.path, digest, record.sizeBytes)
}

/** 在工作区历史里找与交付摘要、大小一致的版本；优先匹配修改后的内容，再匹配修改前的内容。 */
internal fun matchDeliveryHistoryVersion(
    revisions: List<WorkspaceTextRevision>,
    path: String,
    digestSha256: String,
    sizeBytes: Long,
): WorkspaceDeliveryHistoryVersion? {
    if (!isWorkspaceSha256Hex(digestSha256)) return null
    for (revision in revisions) {
        val written = revision.written
        if (written.path == path && written.exists && written.sizeBytes == sizeBytes &&
            written.contentSha256.equals(digestSha256, ignoreCase = true)
        ) {
            return WorkspaceDeliveryHistoryVersion(revision.id, WorkspaceHistoryPoint.AFTER)
        }
        val before = revision.before ?: continue
        if (revision.beforeDigest?.equals(digestSha256, ignoreCase = true) != true) continue
        val beforeBytes = before.toByteArray(Charsets.UTF_8)
        if (beforeBytes.size.toLong() == sizeBytes &&
            Hashing.sha256Hex(beforeBytes).equals(digestSha256, ignoreCase = true)
        ) {
            return WorkspaceDeliveryHistoryVersion(revision.id, WorkspaceHistoryPoint.BEFORE)
        }
    }
    return null
}
